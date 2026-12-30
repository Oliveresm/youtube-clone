"""Creates the test videos, so that none is stored in git."""

import subprocess


def ffmpeg(*options, path):
    subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-y", *map(str, options), str(path)], check=True)
    return path


def clip(path, seconds=8, size="640x480", audio=True, rate=30):
    sound = ["-f", "lavfi", "-i", f"sine=duration={seconds}"] if audio else []
    return ffmpeg("-f", "lavfi", "-i", f"testsrc2=size={size}:rate={rate}:duration={seconds}", *sound,
                  "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-c:a", "aac",
                  "-movflags", "+faststart", path=path)


def cut_clip(path):
    """Declares 60 s, but only its beginning is there, about 3 s."""
    content = clip(path, seconds=60, size="1280x720").read_bytes()
    path.write_bytes(content[:len(content) // 20])
    return path


def audio_with_cover(path):
    cover = ffmpeg("-f", "lavfi", "-i", "color=red:size=300x300", "-frames:v", 1, path=path.with_suffix(".jpg"))
    return ffmpeg("-f", "lavfi", "-i", "sine=duration=5", "-i", cover, "-map", 0, "-map", 1,
                  "-c:a", "aac", "-c:v", "copy", "-disposition:v", "attached_pic", path=path)
