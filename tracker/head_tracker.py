#!/usr/bin/env python3
"""
Head tracker for the Fish Tank VR Minecraft mod.

Reads a webcam, locates the face with MediaPipe's FaceLandmarker, estimates the head
position in real-world centimetres relative to the CENTRE OF THE SCREEN, and streams it
as JSON over UDP to the mod.

Run standalone first -- it works with no Minecraft involved:

    python head_tracker.py                 # with debug window
    python head_tracker.py --no-display    # headless
    python head_tracker.py --calibrate     # focal-length calibration helper

Wire protocol: one JSON object per datagram, {"x": float, "y": float, "z": float},
all in centimetres. See HeadPose.java for the coordinate convention.

Uses the MediaPipe Tasks API. The older `mp.solutions.face_mesh` interface that most
tutorials still show was REMOVED in mediapipe 0.10.35 -- `mp.solutions` does not exist
at all any more. Tasks also needs an explicit model file; see MODEL_PATH below.
"""

import argparse
import json
import math
import os
import socket
import time

import cv2
import mediapipe as mp
from mediapipe.tasks import python as mp_python
from mediapipe.tasks.python import vision

# --------------------------------------------------------------------------------------
# Configuration -- measure these for your own setup.
# --------------------------------------------------------------------------------------

UDP_HOST = "127.0.0.1"
UDP_PORT = 5005

# The Tasks API does not bundle weights. Fetch once with:
#   curl -o models/face_landmarker.task https://storage.googleapis.com/mediapipe-models/\
#   face_landmarker/face_landmarker/float16/1/face_landmarker.task
MODEL_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                          "models", "face_landmarker.task")

# Distance between the pupils, in cm. Population mean is ~6.3 cm; adult range is roughly
# 5.5-7.0. This is the ruler the whole depth estimate is built on, so measuring your own
# is the single highest-value calibration you can do: a 5% error here becomes a 5% error
# in every reported z.
INTERPUPILLARY_DISTANCE_CM = 6.3

# Where the webcam sits relative to the centre of the visible screen area, in cm.
# Positive Y = above screen centre. Getting this wrong biases the whole vertical axis
# and makes the diorama look like it is tilted.
#
# Set for the 15" laptop panel: 19 cm tall, so its centre is 9.5 cm below the top edge,
# and the camera sits roughly 1 cm above that edge in the bezel. Re-measure this if you
# move to the ultrawide -- it is not a constant, it is half the screen height plus bezel.
CAMERA_OFFSET_X_CM = 0.0
CAMERA_OFFSET_Y_CM = 10.5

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

# Iris centre indices. These exist because FaceLandmarker emits the 478-point mesh, the
# refined variant that includes the two 5-point iris rings; the base mesh stops at 467.
LEFT_IRIS_CENTER = 468
RIGHT_IRIS_CENTER = 473


def build_landmarker():
    """Creates a FaceLandmarker in VIDEO mode, which keeps tracking state between frames."""
    if not os.path.exists(MODEL_PATH):
        raise SystemExit(
            f"Model file missing: {MODEL_PATH}\n"
            "Download it with the curl command in the MODEL_PATH comment above."
        )

    options = vision.FaceLandmarkerOptions(
        base_options=mp_python.BaseOptions(model_asset_path=MODEL_PATH),
        running_mode=vision.RunningMode.VIDEO,
        num_faces=1,
        min_face_detection_confidence=0.5,
        min_face_presence_confidence=0.5,
        min_tracking_confidence=0.5,
    )
    return vision.FaceLandmarker.create_from_options(options)


class HeadTracker:
    def __init__(self, args):
        self.args = args
        self.smoothed = None

        self.capture = cv2.VideoCapture(CAMERA_INDEX, cv2.CAP_DSHOW)
        self.capture.set(cv2.CAP_PROP_FRAME_WIDTH, FRAME_WIDTH)
        self.capture.set(cv2.CAP_PROP_FRAME_HEIGHT, FRAME_HEIGHT)

        if not self.capture.isOpened():
            raise SystemExit(
                f"Could not open camera {CAMERA_INDEX}.\n"
                "\n"
                "In order of likelihood:\n"
                "  1. No camera is attached. Check Windows Settings > Bluetooth & devices\n"
                "     > Cameras, or run: Get-PnpDevice -Class Camera\n"
                "  2. The camera is a different index. Try CAMERA_INDEX = 1, 2, ...\n"
                "  3. Another application is holding it.\n"
                "  4. Camera access is denied under Settings > Privacy & security > Camera."
            )

        self.frame_width = int(self.capture.get(cv2.CAP_PROP_FRAME_WIDTH))
        self.frame_height = int(self.capture.get(cv2.CAP_PROP_FRAME_HEIGHT))

        self.focal_px = FOCAL_LENGTH_PX or self._focal_from_fov()

        self.landmarker = build_landmarker()
        self.socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)

        print(f"camera      : {self.frame_width}x{self.frame_height}")
        print(f"focal length: {self.focal_px:.1f} px "
              f"({'calibrated' if FOCAL_LENGTH_PX else 'estimated from FOV'})")
        print(f"sending to  : udp://{self.args.host}:{self.args.port}")

    def _focal_from_fov(self):
        """Pinhole model: half-width / tan(half-FOV) gives focal length in pixels."""
        return (self.frame_width / 2.0) / math.tan(math.radians(CAMERA_HFOV_DEGREES) / 2.0)

    def detect(self, frame_rgb, timestamp_ms):
        """Returns the two iris centres in pixel coordinates, or None if no face."""
        mp_image = mp.Image(image_format=mp.ImageFormat.SRGB, data=frame_rgb)
        result = self.landmarker.detect_for_video(mp_image, timestamp_ms)

        if not result.face_landmarks:
            return None

        landmarks = result.face_landmarks[0]

        if len(landmarks) <= RIGHT_IRIS_CENTER:
            return None

        def to_px(index):
            point = landmarks[index]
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
        physical quantity, not on pixel noise scaled by a varying depth."""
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
        # which is what we want -- the tracker must never block on the game.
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
        started = last_frame_time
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

                # VIDEO mode requires timestamps that never go backwards.
                timestamp_ms = int((now - started) * 1000)
                eyes = self.detect(rgb, timestamp_ms)

                position = None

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
            self.landmarker.close()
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
    started = time.perf_counter()

    print("Hold still. Collecting 60 samples...")

    while len(samples) < 60:
        ok, frame = tracker.capture.read()
        if not ok:
            continue

        frame = cv2.flip(frame, 1)
        rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
        timestamp_ms = int((time.perf_counter() - started) * 1000)
        eyes = tracker.detect(rgb, timestamp_ms)

        if eyes:
            pixel_ipd = math.hypot(eyes[1][0] - eyes[0][0], eyes[1][1] - eyes[0][1])
            samples.append(pixel_ipd)

    tracker.capture.release()
    tracker.landmarker.close()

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
