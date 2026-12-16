"""YouTube aur Facebook Video Downloader (Windows EXE).

yt-dlp se video download karta hai, quality chunne ke option ke saath.
ffmpeg (imageio-ffmpeg ke andar) video aur audio ko jod kar MP4 banata hai.
"""

import os
import queue
import threading
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

import yt_dlp

try:
    import imageio_ffmpeg

    FFMPEG_PATH = imageio_ffmpeg.get_ffmpeg_exe()
except Exception:  # ffmpeg na mile to bhi app chale (sirf single-file formats)
    FFMPEG_PATH = None

APP_TITLE = "YouTube & Facebook Downloader"

# Dropdown ke options -> max height (None = sabse acchi quality)
QUALITIES = {
    "Best (sabse acchi)": None,
    "1080p": 1080,
    "720p": 720,
    "480p": 480,
    "360p": 360,
}


def build_format(max_height):
    """Chuni hui quality ke hisaab se yt-dlp ka format string."""
    if not FFMPEG_PATH:
        # ffmpeg ke bina sirf woh file jisme video+audio dono pehle se hon
        return "b" if max_height is None else f"b[height<={max_height}]/b"
    h = "" if max_height is None else f"[height<={max_height}]"
    return (
        f"bv*{h}[ext=mp4]+ba[ext=m4a]/"  # MP4 video + M4A audio (behtareen MP4)
        f"bv*{h}+ba/"                    # koi bhi video + audio
        f"b{h}/b"                        # warna jo bhi mile
    )


def default_download_dir():
    path = os.path.join(os.path.expanduser("~"), "Downloads")
    return path if os.path.isdir(path) else os.path.expanduser("~")


class DownloaderApp:
    def __init__(self, root):
        self.root = root
        self.root.title(APP_TITLE)
        self.root.geometry("560x330")
        self.root.resizable(False, False)

        self.events = queue.Queue()
        self.busy = False

        pad = {"padx": 12, "pady": 6}
        frm = ttk.Frame(root, padding=10)
        frm.pack(fill="both", expand=True)

        ttk.Label(frm, text=APP_TITLE, font=("Segoe UI", 14, "bold")).grid(
            row=0, column=0, columnspan=3, sticky="w", **pad
        )

        ttk.Label(frm, text="Video link:").grid(row=1, column=0, sticky="w", **pad)
        self.url_var = tk.StringVar()
        url_entry = ttk.Entry(frm, textvariable=self.url_var, width=48)
        url_entry.grid(row=1, column=1, sticky="we", **pad)
        ttk.Button(frm, text="Paste", command=self.paste_url).grid(row=1, column=2, **pad)

        ttk.Label(frm, text="Quality:").grid(row=2, column=0, sticky="w", **pad)
        self.quality_var = tk.StringVar(value="720p")
        ttk.Combobox(
            frm,
            textvariable=self.quality_var,
            values=list(QUALITIES.keys()),
            state="readonly",
            width=20,
        ).grid(row=2, column=1, sticky="w", **pad)

        ttk.Label(frm, text="Save folder:").grid(row=3, column=0, sticky="w", **pad)
        self.folder_var = tk.StringVar(value=default_download_dir())
        ttk.Entry(frm, textvariable=self.folder_var, width=48).grid(
            row=3, column=1, sticky="we", **pad
        )
        ttk.Button(frm, text="Badlo", command=self.choose_folder).grid(row=3, column=2, **pad)

        self.download_btn = ttk.Button(frm, text="Download", command=self.start_download)
        self.download_btn.grid(row=4, column=0, columnspan=3, pady=10)

        self.progress = ttk.Progressbar(frm, length=500, mode="determinate", maximum=100)
        self.progress.grid(row=5, column=0, columnspan=3, **pad)

        self.status_var = tk.StringVar(value="Link paste kijiye aur Download dabaiye.")
        ttk.Label(frm, textvariable=self.status_var, wraplength=520).grid(
            row=6, column=0, columnspan=3, sticky="w", **pad
        )

        url_entry.focus()
        self.root.after(100, self.process_events)

    # ---------- UI actions ----------
    def paste_url(self):
        try:
            self.url_var.set(self.root.clipboard_get().strip())
        except tk.TclError:
            pass

    def choose_folder(self):
        folder = filedialog.askdirectory(initialdir=self.folder_var.get())
        if folder:
            self.folder_var.set(folder)

    def start_download(self):
        if self.busy:
            return
        url = self.url_var.get().strip()
        if not url.startswith(("http://", "https://")):
            messagebox.showwarning(APP_TITLE, "Sahi link paste kijiye (https:// se shuru).")
            return
        folder = self.folder_var.get().strip()
        if not os.path.isdir(folder):
            messagebox.showwarning(APP_TITLE, "Save folder maujood nahi hai.")
            return

        self.busy = True
        self.download_btn.config(state="disabled")
        self.progress["value"] = 0
        self.status_var.set("Video ki maloomat li ja rahi hai...")
        max_h = QUALITIES.get(self.quality_var.get())
        threading.Thread(
            target=self.download_worker, args=(url, folder, max_h), daemon=True
        ).start()

    # ---------- Background download ----------
    def download_worker(self, url, folder, max_height):
        def hook(d):
            if d["status"] == "downloading":
                total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
                done = d.get("downloaded_bytes") or 0
                pct = (done / total * 100) if total else 0
                speed = d.get("speed") or 0
                name = os.path.basename(d.get("filename", ""))
                self.events.put(("progress", pct, f"{name}\n{pct:.1f}%  |  {speed / 1048576:.2f} MB/s"))
            elif d["status"] == "finished":
                self.events.put(("progress", 100, "Download mukammal, file tayyar ki ja rahi hai..."))

        opts = {
            "format": build_format(max_height),
            "outtmpl": os.path.join(folder, "%(title).150B [%(id)s].%(ext)s"),
            "merge_output_format": "mp4",
            "noplaylist": True,
            "progress_hooks": [hook],
            "quiet": True,
            "no_warnings": True,
            "windowsfilenames": True,
        }
        if FFMPEG_PATH:
            opts["ffmpeg_location"] = FFMPEG_PATH

        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(url, download=True)
            title = (info or {}).get("title", "Video")
            self.events.put(("done", f"Ho gaya! '{title}' save ho gayi:\n{folder}"))
        except Exception as e:  # noqa: BLE001
            msg = str(e).replace("ERROR: ", "")
            self.events.put(("error", msg))

    # ---------- UI updates from thread ----------
    def process_events(self):
        try:
            while True:
                ev = self.events.get_nowait()
                if ev[0] == "progress":
                    self.progress["value"] = ev[1]
                    self.status_var.set(ev[2])
                elif ev[0] == "done":
                    self.finish()
                    self.progress["value"] = 100
                    self.status_var.set(ev[1])
                elif ev[0] == "error":
                    self.finish()
                    self.status_var.set("Error aaya. Link check kijiye ya dobara koshish kijiye.")
                    messagebox.showerror(APP_TITLE, ev[1][:800])
        except queue.Empty:
            pass
        self.root.after(100, self.process_events)

    def finish(self):
        self.busy = False
        self.download_btn.config(state="normal")


def main():
    root = tk.Tk()
    try:
        ttk.Style().theme_use("vista")
    except tk.TclError:
        pass
    DownloaderApp(root)
    root.mainloop()


if __name__ == "__main__":
    main()
