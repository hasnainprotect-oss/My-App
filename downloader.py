"""ClipNest - YouTube & Facebook Downloader (Windows EXE).

Features: dark modern UI, video preview (thumbnail/title/channel/duration),
asli quality list, MP3 audio, cancel, download history, folder kholo.
"""

import io
import json
import os
import subprocess
import sys
import threading
import time
import urllib.request

import customtkinter as ctk
from PIL import Image, ImageDraw
import yt_dlp

try:
    import imageio_ffmpeg

    FFMPEG_PATH = imageio_ffmpeg.get_ffmpeg_exe()
except Exception:
    FFMPEG_PATH = None

APP_NAME = "ClipNest"
APP_VERSION = "2.0"

# ---------- Rang (theme) ----------
BG = "#0E1020"
CARD = "#171A2E"
CARD_2 = "#1F2340"
BORDER = "#2A2F55"
TEXT = "#EDEFFF"
MUTED = "#8C92B8"
VIOLET = "#7C5CFF"
VIOLET_HOVER = "#6A4AF0"
MINT = "#00D1B2"
RED = "#FF5C7A"
YT_RED = "#FF3B3B"
FB_BLUE = "#3B82F6"

FONT = "Segoe UI"


def resource_path(rel):
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, rel)


def data_dir():
    base = os.environ.get("APPDATA") or os.path.join(os.path.expanduser("~"), ".config")
    path = os.path.join(base, APP_NAME)
    os.makedirs(path, exist_ok=True)
    return path


def default_download_dir():
    path = os.path.join(os.path.expanduser("~"), "Downloads")
    return path if os.path.isdir(path) else os.path.expanduser("~")


def open_path(path):
    try:
        if sys.platform.startswith("win"):
            os.startfile(path)  # noqa: S606
        elif sys.platform == "darwin":
            subprocess.Popen(["open", path])
        else:
            subprocess.Popen(["xdg-open", path])
    except Exception:
        pass


def fmt_duration(sec):
    if not sec:
        return ""
    sec = int(sec)
    h, rem = divmod(sec, 3600)
    m, s = divmod(rem, 60)
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m}:{s:02d}"


def fmt_size(b):
    if not b:
        return ""
    for unit in ("B", "KB", "MB", "GB"):
        if b < 1024:
            return f"{b:.0f} {unit}" if unit in ("B", "KB") else f"{b:.1f} {unit}"
        b /= 1024
    return f"{b:.1f} TB"


def platform_of(url_or_info):
    s = str(url_or_info).lower()
    if "youtu" in s:
        return "YouTube", YT_RED
    if "facebook" in s or "fb.watch" in s or "fb.com" in s:
        return "Facebook", FB_BLUE
    return "Video", VIOLET


def rounded(img, radius):
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, img.size[0] - 1, img.size[1] - 1), radius=radius, fill=255)
    out = Image.new("RGBA", img.size, (0, 0, 0, 0))
    out.paste(img.convert("RGBA"), (0, 0), mask)
    return out


def placeholder_thumb(w, h):
    img = Image.new("RGB", (w, h), CARD_2)
    d = ImageDraw.Draw(img)
    cx, cy = w // 2, h // 2
    d.polygon([(cx - 14, cy - 18), (cx - 14, cy + 18), (cx + 18, cy)], fill=BORDER)
    return rounded(img, 14)


class Cancelled(Exception):
    pass


class History:
    def __init__(self):
        self.path = os.path.join(data_dir(), "history.json")
        try:
            with open(self.path, encoding="utf-8") as f:
                self.items = json.load(f)
        except Exception:
            self.items = []

    def add(self, item):
        self.items.insert(0, item)
        self.items = self.items[:50]
        try:
            with open(self.path, "w", encoding="utf-8") as f:
                json.dump(self.items, f, ensure_ascii=False, indent=1)
        except Exception:
            pass


class ClipNest(ctk.CTk):
    THUMB = (240, 135)

    def __init__(self):
        super().__init__()
        ctk.set_appearance_mode("dark")
        self.title(f"{APP_NAME} - YouTube & Facebook Downloader")
        self.geometry("820x720")
        self.minsize(760, 660)
        self.configure(fg_color=BG)
        try:
            self.iconbitmap(resource_path(os.path.join("assets", "icon.ico")))
        except Exception:
            pass

        self.info = None
        self.heights = []
        self.busy = False
        self.cancel_flag = threading.Event()
        self.history = History()
        self.folder = default_download_dir()

        self._build_header()
        self._build_url_card()
        self._build_preview_card()
        self._build_progress()
        self._build_footer()
        self._build_history()
        self.refresh_history()
        self.set_mode_enabled(False)

    # ================= UI =================
    def _build_header(self):
        top = ctk.CTkFrame(self, fg_color="transparent")
        top.pack(fill="x", padx=24, pady=(20, 8))
        try:
            logo = Image.open(resource_path(os.path.join("assets", "logo.png")))
            self.logo_img = ctk.CTkImage(logo, size=(44, 44))
            ctk.CTkLabel(top, image=self.logo_img, text="").pack(side="left")
        except Exception:
            pass
        titles = ctk.CTkFrame(top, fg_color="transparent")
        titles.pack(side="left", padx=12)
        ctk.CTkLabel(titles, text=APP_NAME, font=(FONT, 24, "bold"), text_color=TEXT).pack(anchor="w")
        ctk.CTkLabel(titles, text="YouTube  •  Facebook  —  video aur MP3 downloader",
                     font=(FONT, 12), text_color=MUTED).pack(anchor="w")
        ctk.CTkLabel(top, text=f"v{APP_VERSION}", font=(FONT, 11), text_color=MUTED,
                     fg_color=CARD, corner_radius=8, width=44, height=24).pack(side="right")

    def _card(self, **pack):
        card = ctk.CTkFrame(self, fg_color=CARD, corner_radius=16, border_width=1, border_color=BORDER)
        card.pack(fill="x", padx=24, **pack)
        return card

    def _build_url_card(self):
        card = self._card(pady=8)
        row = ctk.CTkFrame(card, fg_color="transparent")
        row.pack(fill="x", padx=16, pady=16)
        self.url_entry = ctk.CTkEntry(
            row, height=44, corner_radius=12,
            placeholder_text="YouTube ya Facebook video ka link yahan paste kijiye...",
            fg_color=CARD_2, border_color=BORDER, text_color=TEXT, font=(FONT, 13))
        self.url_entry.pack(side="left", fill="x", expand=True)
        self.url_entry.bind("<Return>", lambda e: self.fetch_info())
        ctk.CTkButton(row, text="Paste", width=80, height=44, corner_radius=12,
                      fg_color=CARD_2, hover_color=BORDER, text_color=TEXT,
                      font=(FONT, 13), command=self.paste).pack(side="left", padx=(10, 0))
        self.check_btn = ctk.CTkButton(row, text="Check  ➜", width=110, height=44, corner_radius=12,
                                       fg_color=VIOLET, hover_color=VIOLET_HOVER,
                                       font=(FONT, 13, "bold"), command=self.fetch_info)
        self.check_btn.pack(side="left", padx=(10, 0))

    def _build_preview_card(self):
        card = self._card(pady=8)
        body = ctk.CTkFrame(card, fg_color="transparent")
        body.pack(fill="x", padx=16, pady=16)

        self.thumb_img = ctk.CTkImage(placeholder_thumb(*self.THUMB), size=self.THUMB)
        self.thumb_lbl = ctk.CTkLabel(body, image=self.thumb_img, text="")
        self.thumb_lbl.pack(side="left")

        info = ctk.CTkFrame(body, fg_color="transparent")
        info.pack(side="left", fill="both", expand=True, padx=(16, 0))

        self.badge = ctk.CTkLabel(info, text="  Link ka intezar  ", font=(FONT, 11, "bold"),
                                  fg_color=CARD_2, text_color=MUTED, corner_radius=8, height=22)
        self.badge.pack(anchor="w")
        self.title_lbl = ctk.CTkLabel(info, text="Video ki details yahan nazar aayengi",
                                      font=(FONT, 15, "bold"), text_color=TEXT,
                                      wraplength=440, justify="left", anchor="w")
        self.title_lbl.pack(anchor="w", fill="x", pady=(8, 2))
        self.meta_lbl = ctk.CTkLabel(info, text="Link paste karke Check dabaiye.",
                                     font=(FONT, 12), text_color=MUTED, anchor="w")
        self.meta_lbl.pack(anchor="w", fill="x")

        opts = ctk.CTkFrame(info, fg_color="transparent")
        opts.pack(anchor="w", fill="x", pady=(14, 0))
        self.mode_var = ctk.StringVar(value="Video")
        self.mode_btn = ctk.CTkSegmentedButton(
            opts, values=["Video", "MP3"], variable=self.mode_var, height=36,
            font=(FONT, 12, "bold"), selected_color=VIOLET, selected_hover_color=VIOLET_HOVER,
            unselected_color=CARD_2, unselected_hover_color=BORDER, fg_color=CARD_2,
            command=lambda v: self.on_mode())
        self.mode_btn.pack(side="left")
        self.quality_var = ctk.StringVar(value="Best")
        self.quality_menu = ctk.CTkOptionMenu(
            opts, variable=self.quality_var, values=["Best"], width=130, height=36,
            corner_radius=10, fg_color=CARD_2, button_color=BORDER, button_hover_color=VIOLET,
            dropdown_fg_color=CARD_2, dropdown_hover_color=VIOLET, font=(FONT, 12))
        self.quality_menu.pack(side="left", padx=10)
        self.dl_btn = ctk.CTkButton(opts, text="⬇  Download", height=36, width=140, corner_radius=10,
                                    fg_color=MINT, hover_color="#00B89C", text_color="#06201C",
                                    font=(FONT, 13, "bold"), command=self.start_download)
        self.dl_btn.pack(side="left")

    def _build_progress(self):
        card = self._card(pady=8)
        inner = ctk.CTkFrame(card, fg_color="transparent")
        inner.pack(fill="x", padx=16, pady=14)
        row = ctk.CTkFrame(inner, fg_color="transparent")
        row.pack(fill="x")
        self.status_lbl = ctk.CTkLabel(row, text="Tayyar", font=(FONT, 12, "bold"),
                                       text_color=TEXT, anchor="w")
        self.status_lbl.pack(side="left")
        self.cancel_btn = ctk.CTkButton(row, text="Cancel", width=80, height=28, corner_radius=8,
                                        fg_color="transparent", border_width=1, border_color=RED,
                                        text_color=RED, hover_color="#3A1A28", font=(FONT, 12),
                                        command=self.cancel)
        self.pct_lbl = ctk.CTkLabel(row, text="", font=(FONT, 12), text_color=MUTED)
        self.pct_lbl.pack(side="right", padx=8)
        self.bar = ctk.CTkProgressBar(inner, height=10, corner_radius=6,
                                      progress_color=VIOLET, fg_color=CARD_2)
        self.bar.set(0)
        self.bar.pack(fill="x", pady=(10, 0))

    def _build_history(self):
        head = ctk.CTkFrame(self, fg_color="transparent")
        head.pack(fill="x", padx=28, pady=(10, 4))
        ctk.CTkLabel(head, text="Download history", font=(FONT, 14, "bold"),
                     text_color=TEXT).pack(side="left")
        self.hist_count = ctk.CTkLabel(head, text="", font=(FONT, 12), text_color=MUTED)
        self.hist_count.pack(side="left", padx=8)
        self.hist_frame = ctk.CTkScrollableFrame(self, fg_color=CARD, corner_radius=16,
                                                 border_width=1, border_color=BORDER, height=120)
        self.hist_frame.pack(fill="both", expand=True, padx=24, pady=(0, 8))

    def _build_footer(self):
        foot = ctk.CTkFrame(self, fg_color="transparent")
        foot.pack(side="bottom", fill="x", padx=24, pady=(4, 16))
        ctk.CTkLabel(foot, text="📁", font=(FONT, 14)).pack(side="left")
        self.folder_lbl = ctk.CTkLabel(foot, text=self.folder, font=(FONT, 12),
                                       text_color=MUTED, anchor="w")
        self.folder_lbl.pack(side="left", padx=6, fill="x", expand=True)
        ctk.CTkButton(foot, text="Folder kholo", width=110, height=32, corner_radius=10,
                      fg_color=CARD_2, hover_color=BORDER, font=(FONT, 12),
                      command=lambda: open_path(self.folder)).pack(side="right")
        ctk.CTkButton(foot, text="Badlo", width=80, height=32, corner_radius=10,
                      fg_color=CARD_2, hover_color=BORDER, font=(FONT, 12),
                      command=self.choose_folder).pack(side="right", padx=8)

    # ================= Helpers =================
    def ui(self, fn, *a):
        self.after(0, lambda: fn(*a))

    def paste(self):
        try:
            self.set_url(self.clipboard_get().strip())
            self.fetch_info()
        except Exception:
            pass

    def set_url(self, text):
        self.url_entry.delete(0, "end")
        self.url_entry.insert(0, text)

    def choose_folder(self):
        folder = ctk.filedialog.askdirectory(initialdir=self.folder)
        if folder:
            self.folder = folder
            self.folder_lbl.configure(text=folder)

    def set_status(self, text, color=TEXT):
        self.status_lbl.configure(text=text, text_color=color)

    def set_mode_enabled(self, on):
        state = "normal" if on else "disabled"
        self.dl_btn.configure(state=state)
        self.quality_menu.configure(state=state if self.mode_var.get() == "Video" else "disabled")
        self.mode_btn.configure(state=state)

    def on_mode(self):
        if self.mode_var.get() == "MP3":
            self.quality_menu.configure(values=["192 kbps", "320 kbps", "128 kbps"], state="normal")
            self.quality_var.set("192 kbps")
        else:
            vals = ["Best"] + [f"{h}p" for h in self.heights]
            self.quality_menu.configure(values=vals, state="normal")
            # 4K jaisi bhari files se bachne ke liye 1080p default (agar maujood ho)
            self.quality_var.set("1080p" if 1080 in self.heights else "Best")

    # ================= Info =================
    def fetch_info(self):
        url = self.url_entry.get().strip()
        if self.busy or not url:
            return
        if not url.startswith(("http://", "https://")):
            self.set_status("Sahi link paste kijiye (https:// se shuru).", RED)
            return
        self.busy = True
        self.check_btn.configure(state="disabled", text="Dekh raha hoon...")
        self.set_mode_enabled(False)
        self.set_status("Video ki details li ja rahi hain...", MUTED)
        name, color = platform_of(url)
        self.badge.configure(text=f"  {name}  ", fg_color=color, text_color="white")
        threading.Thread(target=self._info_worker, args=(url,), daemon=True).start()

    def _info_worker(self, url):
        try:
            opts = {"quiet": True, "no_warnings": True, "noplaylist": True, "skip_download": True}
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(url, download=False)
            if info.get("_type") == "playlist" and info.get("entries"):
                info = next(e for e in info["entries"] if e)
            thumb = self._load_thumb(info)
            self.ui(self._show_info, info, thumb)
        except Exception as e:
            self.ui(self._info_failed, str(e).replace("ERROR: ", ""))

    def _load_thumb(self, info):
        urls = []
        for t in sorted(info.get("thumbnails") or [], key=lambda t: t.get("width") or 0, reverse=True):
            if t.get("url") and str(t["url"]).split("?")[0].endswith((".jpg", ".jpeg", ".png")):
                urls.append(t["url"])
        if info.get("thumbnail"):
            urls.insert(0, info["thumbnail"])
        for u in urls[:4]:
            try:
                req = urllib.request.Request(u, headers={"User-Agent": "Mozilla/5.0"})
                data = urllib.request.urlopen(req, timeout=10).read()
                img = Image.open(io.BytesIO(data)).convert("RGB")
                w, h = self.THUMB
                r = max(w / img.width, h / img.height)
                img = img.resize((int(img.width * r) + 1, int(img.height * r) + 1), Image.LANCZOS)
                l, t = (img.width - w) // 2, (img.height - h) // 2
                return rounded(img.crop((l, t, l + w, t + h)), 14)
            except Exception:
                continue
        return None

    def _show_info(self, info, thumb):
        self.busy = False
        self.info = info
        self.check_btn.configure(state="normal", text="Check  ➜")
        if thumb is not None:
            self.thumb_img = ctk.CTkImage(thumb, size=self.THUMB)
            self.thumb_lbl.configure(image=self.thumb_img)
        name, color = platform_of(info.get("extractor_key") or info.get("webpage_url") or "")
        self.badge.configure(text=f"  {name}  ", fg_color=color, text_color="white")
        self.title_lbl.configure(text=info.get("title") or "Video")
        meta = [x for x in (info.get("uploader") or info.get("channel"),
                            fmt_duration(info.get("duration")),
                            f"{info['view_count']:,} views" if info.get("view_count") else "") if x]
        self.meta_lbl.configure(text="   •   ".join(meta))
        hs = sorted({f.get("height") for f in info.get("formats") or []
                     if f.get("height") and f.get("vcodec") not in (None, "none")}, reverse=True)
        self.heights = [h for h in hs if h >= 144]
        self.on_mode()
        self.set_mode_enabled(True)
        self.set_status("Tayyar — quality chuniye aur Download dabaiye.", MINT)

    def _info_failed(self, msg):
        self.busy = False
        self.check_btn.configure(state="normal", text="Check  ➜")
        self.badge.configure(text="  Error  ", fg_color=RED, text_color="white")
        self.title_lbl.configure(text="Is link se video nahi mili")
        self.meta_lbl.configure(text=msg[:160])
        self.set_status("Link check kijiye. Private video ya login wali video nahi chalegi.", RED)

    # ================= Download =================
    def build_opts(self):
        mode = self.mode_var.get()
        q = self.quality_var.get()
        opts = {
            "outtmpl": os.path.join(self.folder, "%(title).150B [%(id)s].%(ext)s"),
            "noplaylist": True,
            "quiet": True,
            "no_warnings": True,
            "windowsfilenames": True,
            "progress_hooks": [self._hook],
        }
        if FFMPEG_PATH:
            opts["ffmpeg_location"] = FFMPEG_PATH
        if mode == "MP3":
            opts["format"] = "ba/b"
            opts["postprocessors"] = [{"key": "FFmpegExtractAudio", "preferredcodec": "mp3",
                                       "preferredquality": q.split()[0]}]
            return opts
        h = "" if q == "Best" else f"[height<={q.rstrip('p')}]"
        opts["format"] = f"bv*{h}[ext=mp4]+ba[ext=m4a]/bv*{h}+ba/b{h}/b" if FFMPEG_PATH else f"b{h}/b"
        opts["merge_output_format"] = "mp4"
        return opts

    def start_download(self):
        if self.busy or not self.info:
            return
        self.busy = True
        self.cancel_flag.clear()
        self.set_mode_enabled(False)
        self.check_btn.configure(state="disabled")
        self.bar.configure(progress_color=VIOLET)
        self.bar.set(0)
        self.cancel_btn.pack(side="right")
        self.set_status("Download shuru ho raha hai...", TEXT)
        url = self.info.get("webpage_url") or self.url_entry.get().strip()
        threading.Thread(target=self._dl_worker, args=(url, self.build_opts(), self.mode_var.get(),
                                                       self.quality_var.get()), daemon=True).start()

    def _hook(self, d):
        if self.cancel_flag.is_set():
            raise Cancelled()
        if d["status"] == "downloading":
            total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
            done = d.get("downloaded_bytes") or 0
            frac = done / total if total else 0
            speed = d.get("speed") or 0
            eta = d.get("eta")
            parts = [f"{frac * 100:.0f}%", f"{fmt_size(done)} / {fmt_size(total)}" if total else fmt_size(done)]
            if speed:
                parts.append(f"{speed / 1048576:.2f} MB/s")
            if eta:
                parts.append(f"{fmt_duration(eta)} baqi")
            self.ui(self._progress, frac, "Download ho raha hai...", "   •   ".join(parts))
        elif d["status"] == "finished":
            self.ui(self._progress, 1.0, "File tayyar ki ja rahi hai...", "")

    def _progress(self, frac, status, pct):
        self.bar.set(frac)
        self.set_status(status, TEXT)
        self.pct_lbl.configure(text=pct)

    def _dl_worker(self, url, opts, mode, quality):
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(url, download=True)
                path = ""
                if info.get("requested_downloads"):
                    path = info["requested_downloads"][0].get("filepath", "")
                path = path or ydl.prepare_filename(info)
                if mode == "MP3":
                    path = os.path.splitext(path)[0] + ".mp3"
            self.ui(self._done, info, path, mode, quality)
        except Cancelled:
            self.ui(self._failed, "Download cancel kar diya gaya.", True)
        except Exception as e:
            if self.cancel_flag.is_set():
                self.ui(self._failed, "Download cancel kar diya gaya.", True)
            else:
                self.ui(self._failed, str(e).replace("ERROR: ", ""), False)

    def _finish_common(self):
        self.busy = False
        self.cancel_btn.pack_forget()
        self.check_btn.configure(state="normal")
        self.set_mode_enabled(True)

    def _done(self, info, path, mode, quality):
        self._finish_common()
        self.bar.configure(progress_color=MINT)
        self.bar.set(1)
        self.pct_lbl.configure(text="")
        self.set_status("✔  Ho gaya! File save ho gayi.", MINT)
        name, _ = platform_of(info.get("extractor_key") or "")
        self.history.add({
            "title": info.get("title") or "Video",
            "path": path,
            "kind": "MP3" if mode == "MP3" else quality,
            "site": name,
            "time": time.strftime("%d %b %Y, %I:%M %p"),
        })
        self.refresh_history()

    def _failed(self, msg, cancelled):
        self._finish_common()
        self.bar.configure(progress_color=RED)
        self.pct_lbl.configure(text="")
        self.set_status(msg if cancelled else "Error: " + msg[:150], RED)

    def cancel(self):
        self.cancel_flag.set()
        self.set_status("Cancel ho raha hai...", RED)

    # ================= History =================
    def refresh_history(self):
        for w in self.hist_frame.winfo_children():
            w.destroy()
        items = self.history.items
        self.hist_count.configure(text=f"({len(items)})" if items else "")
        if not items:
            ctk.CTkLabel(self.hist_frame, text="Abhi tak koi download nahi hua.",
                         font=(FONT, 12), text_color=MUTED).pack(pady=20)
            return
        for it in items:
            row = ctk.CTkFrame(self.hist_frame, fg_color=CARD_2, corner_radius=10)
            row.pack(fill="x", padx=6, pady=4)
            _, color = platform_of(it.get("site", ""))
            ctk.CTkLabel(row, text=it.get("kind", ""), width=64, height=24, corner_radius=6,
                         fg_color=color if it.get("kind") != "MP3" else MINT,
                         text_color="white" if it.get("kind") != "MP3" else "#06201C",
                         font=(FONT, 11, "bold")).pack(side="left", padx=10, pady=8)
            txt = ctk.CTkFrame(row, fg_color="transparent")
            txt.pack(side="left", fill="x", expand=True)
            title = it.get("title", "")
            ctk.CTkLabel(txt, text=title if len(title) < 70 else title[:67] + "...",
                         font=(FONT, 12, "bold"), text_color=TEXT, anchor="w").pack(anchor="w", fill="x")
            ctk.CTkLabel(txt, text=f"{it.get('site', '')}  •  {it.get('time', '')}",
                         font=(FONT, 11), text_color=MUTED, anchor="w").pack(anchor="w", fill="x")
            p = it.get("path", "")
            ctk.CTkButton(row, text="Kholo", width=70, height=28, corner_radius=8,
                          fg_color=VIOLET, hover_color=VIOLET_HOVER, font=(FONT, 12),
                          command=lambda p=p: open_path(p if os.path.exists(p) else os.path.dirname(p) or self.folder)
                          ).pack(side="right", padx=10)


def main():
    app = ClipNest()
    app.mainloop()


if __name__ == "__main__":
    main()
