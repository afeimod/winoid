"""Paced PCM consumer for host integration tests; never claims Android playback."""
import os
from pathlib import Path
import socket
import threading
import time


class AudioFixture:
    def __init__(self, directory):
        self.directory = Path(directory)
        self.stop = threading.Event()

    def __enter__(self):
        self.directory.mkdir(parents=True, exist_ok=True)
        pipe = self.directory / 'audio.fifo'
        pipe.unlink(missing_ok=True)
        os.mkfifo(pipe, 0o600)
        self.fd = os.open(pipe, os.O_RDWR | os.O_NONBLOCK)
        with socket.socket() as allocation:
            allocation.bind(('127.0.0.1', 0))
            port = allocation.getsockname()[1]

        def consume():
            while not self.stop.is_set():
                try:
                    data = os.read(self.fd, 3840)
                    self.stop.wait(len(data) / 192000 if data else .01)
                except BlockingIOError:
                    self.stop.wait(.01)

        self.thread = threading.Thread(target=consume, daemon=True)
        self.thread.start()
        return {'WINOID_AUDIO_DIR': str(self.directory), 'WINOID_WINE_AUDIO_PORT': str(port)}

    def __exit__(self, *error):
        self.stop.set()
        self.thread.join(2)
        os.close(self.fd)
