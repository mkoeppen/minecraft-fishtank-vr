#!/usr/bin/env python3
"""
Head tracker for the Fish Tank VR Minecraft mod.

Reads a webcam, locates the face with MediaPipe FaceMesh, estimates the head position
in real-world centimetres relative to the CENTRE OF THE SCREEN, and streams it as JSON
over UDP to the mod.

Run standalone first -- it works with no Minecraft involved:

    python head_tracker.py                 # with debug window
    python head_tracker.py --no-display    # headless
    python head_tracker.py --calibrate     # focal-length calibration helper

Wire protocol: one JSON object per datagram, {"x": float, "y": float, "z": float},
all in centimetres. See HeadPose.java for the coordinate convention.
"""

import argparse
import json
import math
import socket
import time

import cv2

# Uses the legacy `mp.solutions.face_mesh` API. It is widely used and still shipped, but
# MediaPipe has been migrating to the newer Tasks API (`mediapipe.tasks.python.vision`)
# and the solutions namespace is on its way out. If this import or `mp.solutions.face_mesh`
# raises AttributeError on a future version, that migration is the reason -- the pin in
# requirements.txt exists to keep that from happening unannounced.
import mediapipe as mp

# --------------------------------------------------------------------------------------
# Configuration -- measure these for your own setup.
# --------------------------------------------------------------------------------------

UDP_HOST = "127.0.0.1"
UDP_PORT = 5005

# Distance between the pupils, in cm. Population mean is ~6.3 cm; adult range is roughly
# 5.5-7.0. This is the ruler the whole depth estimate is built on, so measuring your own
# is the single highest-value calibration you can do: a 5% error here becomes a 5% error
# in every reported z.
INTERPUPILLARY_DISTANCE_CM = 6.3

# Where the webcam sits relative to the centre of the visible screen area, in cm.
# A camera clipped to the top bezel of a 27" monitor is roughly 19 cm above centre.
# Positive Y = above screen centre. Getting this wrong biases the whole vertical axis
# and makes the diorama look like it is tilted.
CAMERA_OFFSET_X_CM = 0.0
CAMERA_OFFSET_Y_CM = 19.0

# Horizontal field of view of the webcam, in degrees. Used only to seed the focal length
# when you have not calibrated; most laptop/USB webcams are 55-78. Run --calibrate to
# replace this guess with a measured value.
CAMERA_HFOV_DEGREES = 60.0

# Set this (in pixels) from the --calibrate output to override the FOV-derived estimate.
FOCAL_LENGTH_PX = None

# Exponential moving average factor, per frame, in [0, 1].
# Higher = more responsive but jitterier; lower = smoother but laggier. Latency is very
# perceptible in head tracking -- it reads as the world "sloshing" behind the glass --
# so resist smoothing harder than you need to.
EMA_ALPHA = 0.35

SEND_RATE_HZ = 60

CAMERA_INDEX = 0
FRAME_WIDTH = 1280
FRAME_HEIGHT = 720

# MediaPipe FaceMesh landmark indices for the iris centres. These require
# refine_landmarks=True; without it the mesh stops at index 467 and these do not exist.
LEFT_IRIS_CENTER = 468
RIGHT_IRIS_CENTER = 473


class HeadTracker:
    def __init__(self, args):
        self.args = args
        self.smoothed = None

        self.capture = cv2.VideoCapture(CAMERA_INDEX, cv2.CAP_DSHOW)
        self.capture.set(cv2.CAP_PROP_FRAME_WIDTH, FRAME_WIDTH)
        self.capture.set(cv2.CAP_PROP_FRAME_HEIGHT, FRAME_HEIGHT)

        if not self.capture.isOpened():
            raise RuntimeError(
                f"Could not open camera {CAMERA_INDEX}. Is another app using the webcam?"
            )

        self.frame_width = int(self.capture.get(cv2.CAP_PROP_FRAME_WIDTH))
        self.frame_height = int(self.capture.get(cv2.CAP_PROP_FRAME_HEIGHT))

        self.focal_px = FOCAL_LENGTH_PX or self._focal_from_fov()

        self.face_mesh = mp.solutions.face_mesh.FaceMesh(
            max_num_faces=1,
            refine_landmarks=True,  # required for the iris landmarks
            min_detection_confidence=0.5,
            min_tracking_confidence=0.5,
        )

        self.socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)

        print(f"camera      : {self.frame_width}x{self.frame_height}")
        print(f"focal length: {self.focal_px:.1f} px "
              f"({'calibrated' if FOCAL_LENGTH_PX else 'estimated from FOV'})")
        print(f"sending to  : udp://{self.args.host}:{self.args.port}")

    def _focal_from_fov(self):
        """Pinhole model: half-width / tan(half-FOV) gives focal length in pixels."""
        return (self.frame_width / 2.0) / math.tan(math.radians(CAMERA_HFOV_DEGREES) / 2.0)

    def _iris_centers(self, landmarks):
        """Returns the two iris centres in pixel coordinates, or None if unavailable."""
        if len(landmarks.landmark) <= RIGHT_IRIS_CENTER:
            return None

        def to_px(index):
            point = landmarks.landmark[index]
            return (point.x * self.frame_width, point.y * self.frame_height)

        return to_px(LEFT_IRIS_CENTER), to_px(RIGHT_IRIS_CENTER)

    def _estimate_position(self, left_eye, right_eye):
        """
        Converts two iris positions in pixels into a head position in cm,
        relative to the centre of the screen.
        """
        pixel_ipd = math.hypot(right_eye[0] - left_eye[0], right_eye[1] - left_eye[1])

        if pixel_ipd < 1.0:
            return None

        # Similar triangles: a known real width, its apparent pixel width, and the focal
        # length determine depth. This is the standard monocular depth trick and it is
        # only as good as INTERPUPILLARY_DISTANCE_CM.
        z_cm = (INTERPUPILLARY_DISTANCE_CM * self.focal_px) / pixel_ipd

        # Midpoint between the eyes, as an offset from the image centre in pixels.
        mid_x = (left_eye[0] + right_eye[0]) / 2.0
        mid_y = (left_eye[1] + right_eye[1]) / 2.0

        offset_x_px = mid_x - self.frame_width / 2.0
        offset_y_px = mid_y - self.frame_height / 2.0

        # Back-project pixel offsets to cm at the estimated depth.
        x_cm = (offset_x_px / self.focal_px) * z_cm
        # Image Y grows downward, world Y grows upward.
        y_cm = -(offset_y_px / self.focal_px) * z_cm

        # Re-origin from the camera to the centre of the screen.
        x_cm += CAMERA_OFFSET_X_CM
        y_cm += CAMERA_OFFSET_Y_CM

        return (x_cm, y_cm, z_cm)

    def _smooth(self, position):
        """Per-axis EMA. Applied after the cm conversion so the filter acts on the
        physical quantity, not on pixel noise that has been scaled by a varying depth."""
        if self.smoothed is None:
            self.smoothed = position
            return self.smoothed

        self.smoothed = tuple(
            EMA_ALPHA * new + (1.0 - EMA_ALPHA) * old
            for new, old in zip(position, self.smoothed)
        )
        return self.smoothed

    def _send(self, position):
        payload = json.dumps({
            "x": round(position[0], 2),
            "y": round(position[1], 2),
            "z": round(position[2], 2),
        }).encode("utf-8")

        # Fire and forget. If the mod is not listening the packet is simply dropped,
        # which is exactly what we want -- the tracker must never block on the game.
        self.socket.sendto(payload, (self.args.host, self.args.port))

    def _draw_debug(self, frame, left_eye, right_eye, position, fps):
        cv2.circle(frame, (int(left_eye[0]), int(left_eye[1])), 3, (0, 255, 0), -1)
        cv2.circle(frame, (int(right_eye[0]), int(right_eye[1])), 3, (0, 255, 0), -1)
        cv2.line(frame,
                 (int(left_eye[0]), int(left_eye[1])),
                 (int(right_eye[0]), int(right_eye[1])),
                 (0, 255, 0), 1)

        lines = [
            f"x {position[0]:+7.1f} cm",
            f"y {position[1]:+7.1f} cm",
            f"z {position[2]:7.1f} cm",
            f"{fps:.0f} fps",
        ]

        for i, line in enumerate(lines):
            cv2.putText(frame, line, (10, 30 + i * 28),
                        cv2.FONT_HERSHEY_SIMPLEX, 0.8, (0, 255, 255), 2)

        return frame

    def run(self):
        interval = 1.0 / SEND_RATE_HZ
        last_send = 0.0
        last_print = 0.0
        last_frame_time = time.perf_counter()
        fps = 0.0

        try:
            while True:
                ok, frame = self.capture.read()

                if not ok:
                    print("dropped frame")
                    continue

                # Mirror, so that moving your head to your right moves it right on screen.
                # Every downstream sign convention assumes this flip has happened.
                frame = cv2.flip(frame, 1)

                now = time.perf_counter()
                delta = now - last_frame_time
                if delta > 0:
                    fps = 0.9 * fps + 0.1 * (1.0 / delta)
                last_frame_time = now

                rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
                result = self.face_mesh.process(rgb)

                position = None
                eyes = None

                if result.multi_face_landmarks:
                    eyes = self._iris_centers(result.multi_face_landmarks[0])

                    if eyes:
                        raw = self._estimate_position(eyes[0], eyes[1])

                        if raw:
                            position = self._smooth(raw)

                            if now - last_send >= interval:
                                self._send(position)
                                last_send = now

                if not self.args.no_display:
                    if position and eyes:
                        frame = self._draw_debug(frame, eyes[0], eyes[1], position, fps)
                    else:
                        cv2.putText(frame, "no face", (10, 30),
                                    cv2.FONT_HERSHEY_SIMPLEX, 0.8, (0, 0, 255), 2)

                    cv2.imshow("head tracker  [q] quit", frame)

                    if cv2.waitKey(1) & 0xFF == ord("q"):
                        break
                elif position and now - last_print >= 0.1:
                    last_print = now
                    print(f"\rx {position[0]:+7.1f}  y {position[1]:+7.1f}  "
                          f"z {position[2]:7.1f}", end="", flush=True)

        except KeyboardInterrupt:
            print("\ninterrupted")
        finally:
            self.capture.release()
            cv2.destroyAllWindows()


def calibrate(args):
    """
    Focal-length calibration.

    Sit at a measured distance from the CAMERA (a tape measure to the lens, not to the
    screen), keep still, and read off the suggested FOCAL_LENGTH_PX. This removes the
    guesswork in CAMERA_HFOV_DEGREES and is worth the two minutes.
    """
    distance = float(input("Measured distance from camera lens to your eyes, in cm: "))

    tracker = HeadTracker(args)
    samples = []

    print("Hold still. Collecting 60 samples...")

    while len(samples) < 60:
        ok, frame = tracker.capture.read()
        if not ok:
            continue

        frame = cv2.flip(frame, 1)
        result = tracker.face_mesh.process(cv2.cvtColor(frame, cv2.COLOR_BGR2RGB))

        if result.multi_face_landmarks:
            eyes = tracker._iris_centers(result.multi_face_landmarks[0])
            if eyes:
                pixel_ipd = math.hypot(eyes[1][0] - eyes[0][0], eyes[1][1] - eyes[0][1])
                samples.append(pixel_ipd)

    tracker.capture.release()

    mean_ipd_px = sum(samples) / len(samples)
    focal = (mean_ipd_px * distance) / INTERPUPILLARY_DISTANCE_CM

    print(f"\nmean pixel IPD : {mean_ipd_px:.1f} px")
    print(f"FOV-derived    : {tracker._focal_from_fov():.1f} px")
    print(f"calibrated     : {focal:.1f} px")
    print(f"\nSet FOCAL_LENGTH_PX = {focal:.1f} in this file.")


def main():
    parser = argparse.ArgumentParser(description="Fish Tank VR head tracker")
    parser.add_argument("--host", default=UDP_HOST)
    parser.add_argument("--port", type=int, default=UDP_PORT)
    parser.add_argument("--no-display", action="store_true",
                        help="run without the debug window")
    parser.add_argument("--calibrate", action="store_true",
                        help="run focal-length calibration and exit")

    args = parser.parse_args()

    if args.calibrate:
        calibrate(args)
    else:
        HeadTracker(args).run()


if __name__ == "__main__":
    main()
