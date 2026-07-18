package dev.markus.terrarium.tracking;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.markus.terrarium.TerrariumClient;
import dev.markus.terrarium.config.TerrariumConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Listens on a loopback UDP socket for head-position packets from the Python tracker
 * and exposes the most recent one.
 *
 * <p>Deliberately "latest wins" rather than queued: for head tracking a stale sample is
 * worthless, so buffering would only add latency. The renderer always wants the newest
 * value and nothing else.
 *
 * <p>Smoothing (EMA) happens tracker-side in Python, not here -- doing it once, at the
 * source, keeps this class a pure transport.
 */
public final class HeadTrackerReceiver {

	private static final Logger LOGGER = LoggerFactory.getLogger("terrarium/udp");

	/** Generous vs. the ~60 byte payload; oversized packets are truncated, not crashes. */
	private static final int BUFFER_SIZE = 512;

	/** Bounds how long {@link #stop()} can block waiting for the receive loop to notice. */
	private static final int SOCKET_TIMEOUT_MILLIS = 1000;

	private final TerrariumConfig config;

	private volatile HeadPose latest = HeadPose.defaultPose();
	private volatile boolean running = false;
	private volatile long packetCount = 0;

	private Thread thread;
	private DatagramSocket socket;

	/** Throttles the debug log so a 60 Hz stream doesn't flood latest.log. */
	private long lastLogNanos = 0;
	private static final long LOG_INTERVAL_NANOS = 1_000_000_000L;

	public HeadTrackerReceiver(TerrariumConfig config) {
		this.config = config;
	}

	public void start() {
		if (running) {
			return;
		}

		running = true;
		thread = new Thread(this::receiveLoop, "terrarium-head-tracker");
		// Daemon: a stuck receive must never keep the game's JVM alive on quit.
		thread.setDaemon(true);
		thread.start();
	}

	public void stop() {
		running = false;

		// Closing the socket unblocks a receive() that is mid-timeout.
		if (socket != null && !socket.isClosed()) {
			socket.close();
		}

		if (thread != null) {
			try {
				thread.join(2000);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}

	/**
	 * The most recent pose, or the centred default pose if the tracker has never sent
	 * anything or has gone silent for longer than the configured staleness window.
	 */
	public HeadPose current() {
		HeadPose pose = latest;

		if (pose.ageMillis() > staleAfterMillis()) {
			return HeadPose.defaultPose();
		}

		return pose;
	}

	/** True if fresh tracker data is arriving right now. */
	public boolean isReceiving() {
		return running && latest.ageMillis() <= staleAfterMillis();
	}

	/**
	 * Read from the live config rather than the instance captured at construction, so a
	 * config reload takes effect without restarting the game.
	 *
	 * <p>{@link TerrariumConfig#udpPort} deliberately does NOT work this way: it is bound
	 * into an open socket, so changing it still requires a restart.
	 */
	private double staleAfterMillis() {
		return TerrariumClient.config().staleAfterMillis;
	}

	public long packetCount() {
		return packetCount;
	}

	private void receiveLoop() {
		try {
			// Bind to loopback only. This socket should never be reachable off-machine.
			socket = new DatagramSocket(config.udpPort, InetAddress.getLoopbackAddress());
			socket.setSoTimeout(SOCKET_TIMEOUT_MILLIS);
			LOGGER.info("Head tracker listening on 127.0.0.1:{}", config.udpPort);
		} catch (Exception e) {
			LOGGER.error("Could not bind UDP port {} -- is another instance running?", config.udpPort, e);
			running = false;
			return;
		}

		byte[] buffer = new byte[BUFFER_SIZE];

		while (running) {
			DatagramPacket packet = new DatagramPacket(buffer, buffer.length);

			try {
				socket.receive(packet);
			} catch (SocketTimeoutException e) {
				// Expected: no tracker data this second. Loop round and re-check `running`.
				continue;
			} catch (Exception e) {
				if (running) {
					LOGGER.warn("UDP receive failed", e);
				}
				continue;
			}

			String payload = new String(packet.getData(), packet.getOffset(), packet.getLength(), StandardCharsets.UTF_8);

			HeadPose pose = parse(payload);

			if (pose != null) {
				latest = pose;
				packetCount++;
				maybeLog(pose);
			}
		}

		if (!socket.isClosed()) {
			socket.close();
		}

		LOGGER.info("Head tracker receiver stopped after {} packets", packetCount);
	}

	/** Returns null on malformed input; a bad packet is dropped, never fatal. */
	private HeadPose parse(String payload) {
		try {
			JsonObject json = JsonParser.parseString(payload).getAsJsonObject();

			double x = json.get("x").getAsDouble();
			double y = json.get("y").getAsDouble();
			double z = json.get("z").getAsDouble();

			// A non-positive or absurd distance would make the frustum degenerate, so
			// reject it here rather than letting it reach the projection maths.
			if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || z <= 1.0) {
				LOGGER.warn("Discarding implausible head pose: {}", payload);
				return null;
			}

			return new HeadPose(x, y, z, System.nanoTime());
		} catch (Exception e) {
			LOGGER.warn("Malformed head-tracking packet: {}", payload);
			return null;
		}
	}

	private void maybeLog(HeadPose pose) {
		long now = System.nanoTime();

		if (now - lastLogNanos < LOG_INTERVAL_NANOS) {
			return;
		}

		lastLogNanos = now;
		// Locale.ROOT: without it a German JVM logs "-12,5" while the wire format uses
		// dots, which makes the log annoying to parse and to compare against the tracker.
		LOGGER.info("head x={} cm  y={} cm  z={} cm  ({} packets)",
				String.format(Locale.ROOT, "%+6.1f", pose.x()),
				String.format(Locale.ROOT, "%+6.1f", pose.y()),
				String.format(Locale.ROOT, "%6.1f", pose.z()),
				packetCount);
	}
}
