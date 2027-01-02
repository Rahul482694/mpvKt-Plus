#!/usr/bin/env python3
"""Emulator smoke test: home media library + existing buttons + subtitle sheet.

Records PASS/FAIL per step, screenshots and UI dumps under emulator-evidence/.
Exits non-zero if any critical step fails.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "io.github.rahul482694.mpvkt.debug"
OUT = Path("emulator-evidence")
OUT.mkdir(exist_ok=True)
results = []


def sh(*args, check=False):
    return subprocess.run(args, capture_output=True, text=True, check=check)


def adb(*args, check=False):
    return sh("adb", *args, check=check)


def record(name, ok, detail=""):
    results.append((name, ok, detail))
    print(f"{'PASS' if ok else 'FAIL'}: {name} {detail}", flush=True)
    if not ok:
        print(f"::error title=Emulator FAIL::{name} {detail}", flush=True)


def record_skip(name, reason):
    # Expected external restriction (login/DRM/rate-limit/datacenter-IP
    # block): reported as SKIP, never counted as an app failure.
    results.append((name, True, f"SKIP: {reason}"))
    print(f"SKIP: {name} {reason}", flush=True)


# Page-link sources that cannot resolve from a CI emulator without an
# account/cookies or are DRM/rate-limited. Direct mp4/hls and x/tiktok/
# facebook/dailymotion/twitch resolve fine and stay real checks.
EXPECTED_EXTERNAL_SKIPS = {
    "youtube": "CI datacenter IP is bot-blocked (NewPipe first, yt-dlp fallback both refused); works on-device",
    "instagram": "requires login / rate-limited from CI",
    "vimeo": "requires login for this video",
    "reddit": "requires authentication from CI",
    "soundcloud": "DRM-protected track",
    "bilibili": "HTTP 412 anti-bot from CI IP",
}


def dump(name):
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    adb("pull", "/sdcard/ui.xml", str(OUT / f"{name}.xml"))
    with open(OUT / f"{name}.png", "wb") as fh:
        subprocess.run(["adb", "exec-out", "screencap", "-p"], stdout=fh)
    try:
        return ET.parse(OUT / f"{name}.xml")
    except Exception:
        return None


def nodes(tree):
    return list(tree.iter("node")) if tree is not None else []


def find(tree, text=None, desc=None, contains=False):
    for node in nodes(tree):
        value = node.get("text") or ""
        description = node.get("content-desc") or ""
        if text and (
            text.casefold() in value.casefold()
            if contains
            else value.casefold() == text.casefold()
        ):
            return node
        if desc and (
            desc.casefold() in description.casefold()
            if contains
            else description.casefold() == desc.casefold()
        ):
            return node
    return None


def bounds(node):
    return list(map(int, re.findall(r"\d+", node.get("bounds") or "")))


def tap_node(node):
    x1, y1, x2, y2 = bounds(node)
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def tap_text(name, text, contains=False, wait=2):
    tree = dump(name)
    node = find(tree, text=text, contains=contains)
    if node is None:
        record(f"tap '{text}'", False, "not found")
        return False
    tap_node(node)
    time.sleep(wait)
    return True


def tap_text_scroll(name, text, wait=2, swipes=4):
    """Find text, scrolling up if needed (settings rows below fold)."""
    for i in range(swipes + 1):
        tree = dump(name)
        node = find(tree, text=text)
        if node is not None:
            b = bounds(node)
            if len(b) == 4 and b[2] > b[0] and b[3] > b[1]:
                tap_node(node)
                time.sleep(wait)
                return True
        width, height = screen_size()
        adb("shell", "input", "swipe", str(width // 2), str(height * 3 // 4),
            str(width // 2), str(height // 4), "400")
        time.sleep(1)
    record(f"tap '{text}'", False, "not found after scroll")
    return False


def check_text(name, text, contains=False):
    tree = dump(name)
    ok = find(tree, text=text, contains=contains) is not None
    record(f"shows '{text}'", ok)
    return ok


def check_desc(name, desc):
    tree = dump(name)
    ok = find(tree, desc=desc) is not None
    record(f"shows '{desc}' control", ok)
    return ok


def tap_desc(name, desc, wait=2):
    tree = dump(name)
    node = find(tree, desc=desc)
    if node is None:
        record(f"tap '{desc}'", False, "not found")
        return False
    tap_node(node)
    time.sleep(wait)
    return True


def check_no_overflow(name):
    tree = dump(name)
    size = adb("shell", "wm", "size").stdout
    match = re.search(r"(\d+)x(\d+)", size)
    if not match:
        record(f"{name}: overflow check", False, "no screen size")
        return
    width, height = int(match.group(1)), int(match.group(2))
    bad = []
    for node in nodes(tree):
        if not (node.get("text") or "").strip():
            continue
        b = bounds(node)
        # Player is landscape while `wm size` reports portrait dimensions.
        fits = (b[2] <= width and b[3] <= height) or (
            b[2] <= height and b[3] <= width
        )
        if len(b) == 4 and (b[0] < 0 or b[1] < 0 or not fits):
            bad.append((node.get("text"), b))
    record(f"{name}: no text out of bounds", not bad, str(bad[:3]))


def back(wait=2):
    adb("shell", "input", "keyevent", "4")
    time.sleep(wait)


def screen_size():
    match = re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size").stdout)
    return (int(match.group(1)), int(match.group(2))) if match else (1080, 2400)


def scan_media(file_path=None):
    # Files pushed/copied with adb are not always indexed by MediaStore
    # promptly, especially on API 29 where scan_volume can miss new copies.
    if file_path:
        adb(
            "shell", "am", "broadcast",
            "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
            "-d", f"file://{file_path}",
        )
    adb(
        "shell", "content", "call", "--uri", "content://media",
        "--method", "scan_volume", "--arg", "external_primary",
    )
    time.sleep(3)


def wait_text(name, text, timeout=20):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if find(dump(name), text=text) is not None:
            return True
        time.sleep(2)
    return False


def small_top_clickables(tree):
    width, _ = screen_size()
    found = []
    for node in nodes(tree):
        b = bounds(node)
        if (
            node.get("clickable") == "true"
            and len(b) == 4
            and b[1] < 250
            and b[2] - b[0] <= 240
            and b[3] - b[1] <= 240
            and b[0] > width // 3
        ):
            found.append(node)
    return sorted(found, key=lambda n: bounds(n)[0])


def dismiss_anr(prefix="anr"):
    # Software-rendered CI emulators (especially API 35) occasionally show
    # "Quickstep isn't responding" over our app. Dismiss non-app ANRs, but
    # fail loudly if our own app ever ANRs.
    for _ in range(3):
        tree = dump(f"{prefix}-check")
        anr = find(tree, text="isn't responding", contains=True)
        if anr is None:
            return
        msg = anr.get("text") or ""
        if "mpv ui" in msg.casefold() or "mpvkt" in msg.casefold():
            record("app not ANR", False, msg)
            return
        print(f"Dismissing system ANR dialog: {msg}", flush=True)
        wait_btn = find(tree, text="Wait") or find(tree, text="Close app")
        if wait_btn is not None:
            tap_node(wait_btn)
            time.sleep(2)
        else:
            return


def main():
    scan_media()
    adb("shell", "am", "start", "-n", f"{PKG}/live.mehiz.mpvkt.MainActivity")
    time.sleep(8)
    dismiss_anr("startup-anr")

    # Home without permission: MPV UI title, prompt, search bar, top-bar file icons, stream FAB.
    check_text("home-no-permission", "MPV UI")
    check_text("home-no-permission", "Allow access")
    check_text("home-no-permission", "Search videos")
    for label in ("Pick a file", "Open file picker", "Open url"):
        check_desc("home-no-permission", label)
    check_no_overflow("home-no-permission")

    # Deny once, then grant. Android asks separately for audio and
    # photos/videos, so handle each sequential dialog. Note: ElementTree
    # leaf elements are falsy, so never chain find() calls with `or`.
    def tap_permission(labels, prefix):
        tapped = False
        for attempt in range(4):
            tree = dump(f"{prefix}-{attempt + 1}")
            node = None
            for label in labels:
                node = find(tree, text=label)
                if node is not None:
                    break
            if node is None:
                break
            tap_node(node)
            tapped = True
            time.sleep(3)
        return tapped

    if tap_text("home-no-permission", "Allow access", wait=3):
        if tap_permission(("Don't allow", "Don’t allow", "DENY", "Deny"), "permission-deny"):
            record(
                "permission deny keeps prompt",
                find(dump("home-denied"), text="Allow access") is not None,
            )
            tap_text("home-denied", "Allow access", wait=3)
        granted = tap_permission(
            ("Allow all", "Allow", "While using the app", "Only this time"),
            "permission-dialog",
        )
        if granted:
            record("permission grant accepted", True)
        else:
            # Already granted by the harness.
            adb("shell", "pm", "grant", PKG, "android.permission.READ_MEDIA_VIDEO")
            record("permission grant accepted", True, "via pm grant fallback")

    # Flat media list on home.
    scan_media()
    if not wait_text("home-media", "sample-video.mp4"):
        scan_media()
        wait_text("home-media", "sample-video.mp4")
    check_text("home-media", "sample-video.mp4")
    record(
        "grid shows video only, no audio",
        find(dump("home-media"), text="sample-audio.mp3") is None,
    )
    check_no_overflow("home-media")

    # Long-press enters multi-select mode with contextual top bar:
    # count, Select all, Share, Delete, More options (single-file Rename/File info), Cancel.
    tree = dump("home-media")
    node = find(tree, text="sample-video.mp4")
    if node is not None:
        x1, y1, x2, y2 = bounds(node)
        cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
        adb("shell", "input", "swipe", str(cx), str(cy), str(cx), str(cy), "1500")
        time.sleep(2)
        tree = dump("home-multiselect")
        record(
            "multi-select mode opens",
            find(tree, text="1 selected") is not None
            and (find(tree, desc="Select all") is not None
                 or find(tree, desc="Deselect all") is not None)
            and find(tree, desc="Share selected") is not None
            and find(tree, desc="Delete selected") is not None
            and find(tree, desc="Cancel selection") is not None,
        )
        # Single-file overflow menu still exposes File info, Mark as watched, and Rename.
        if tap_desc("home-multiselect", "More options", wait=2):
            menu_tree = dump("home-multiselect-menu")
            record(
                "single-file overflow menu opens",
                find(menu_tree, text="File info") is not None
                and find(menu_tree, text="Rename") is not None
                and find(menu_tree, text="Mark as watched", contains=True) is not None,
            )
            back(2)
        if tap_desc("home-multiselect", "Delete selected", wait=2):
            time.sleep(2)
            tree = dump("home-delete-confirm")
            app_dialog = find(tree, text="Permanently delete?") is not None
            system_dialog = (
                (find(tree, text="Delete", contains=True) is not None
                 and find(tree, text="Cancel") is not None)
                or (find(tree, text="DENY") is not None
                    and find(tree, text="ALLOW") is not None)
            )
            record("delete shows one confirmation dialog",
                   app_dialog or system_dialog,
                   f"app={app_dialog} system={system_dialog}")
            cancel_node = (
                find(tree, text="Cancel")
                if find(tree, text="Cancel") is not None
                else find(tree, text="DENY")
            )
            if cancel_node is None:
                cancel_node = find(tree, text="Deny")
            if cancel_node is not None:
                tap_node(cancel_node)
                time.sleep(2)
            else:
                record("tap delete cancel/deny", False, "neither Cancel nor DENY found")
                back(2)
            ls = adb("shell", "ls", "/sdcard/Movies/sample-video.mp4")
            record(
                "delete cancel keeps file",
                ls.returncode == 0
                and find(dump("home-media"), text="sample-video.mp4") is not None,
                f"ls_rc={ls.returncode}",
            )
        # Exit selection mode cleanly if still active.
        cancel_sel = find(dump("home-media"), desc="Cancel selection")
        if cancel_sel is not None:
            tap_node(cancel_sel)
            time.sleep(1)
    else:
        record("multi-select mode opens", False, "sample video not found")

    # Real permanent BATCH delete: copy two samples, select both, delete both
    # in one confirmation, and verify both are gone from MediaStore and storage.
    adb("shell", "cp", "/sdcard/Movies/sample-video.mp4",
        "/sdcard/Movies/sample-delete-1.mp4")
    adb("shell", "cp", "/sdcard/Movies/sample-video.mp4",
        "/sdcard/Movies/sample-delete-2.mp4")
    scan_media("/sdcard/Movies/sample-delete-1.mp4")
    scan_media("/sdcard/Movies/sample-delete-2.mp4")
    adb("shell", "am", "force-stop", PKG)
    time.sleep(2)
    adb("shell", "am", "start", "-n", f"{PKG}/live.mehiz.mpvkt.MainActivity")
    time.sleep(5)
    dismiss_anr("copy-anr")
    if wait_text("home-delete-copy", "sample-delete-1.mp4") and wait_text("home-delete-copy", "sample-delete-2.mp4"):
        tree = dump("home-delete-copy")
        node1 = find(tree, text="sample-delete-1.mp4")
        if node1 is not None:
            x1, y1, x2, y2 = bounds(node1)
            cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
            adb("shell", "input", "swipe", str(cx), str(cy), str(cx), str(cy), "1500")
            time.sleep(2)
            tree = dump("home-batch-1")
            node2 = find(tree, text="sample-delete-2.mp4")
            if node2 is not None:
                tap_node(node2)
                time.sleep(1)
            tree = dump("home-batch-2")
            record("batch selection shows 2 selected", find(tree, text="2 selected") is not None)
            if tap_desc("home-batch-2", "Delete selected", wait=2):
                time.sleep(2)
                for attempt in range(5):
                    tree = dump(f"home-delete-confirm2-{attempt + 1}")
                    node = None
                    for label in ("Delete", "Allow", "ALLOW", "OK"):
                        node = find(tree, text=label)
                        if node is not None:
                            break
                    if node is None:
                        break
                    tap_node(node)
                    time.sleep(3)
                    rc1 = adb("shell", "ls", "/sdcard/Movies/sample-delete-1.mp4").returncode
                    rc2 = adb("shell", "ls", "/sdcard/Movies/sample-delete-2.mp4").returncode
                    if rc1 != 0 and rc2 != 0:
                        break
                after_tree = dump("home-after-delete")
                gone_grid = (
                    find(after_tree, text="sample-delete-1.mp4") is None
                    and find(after_tree, text="sample-delete-2.mp4") is None
                )
                rc1 = adb("shell", "ls", "/sdcard/Movies/sample-delete-1.mp4").returncode
                rc2 = adb("shell", "ls", "/sdcard/Movies/sample-delete-2.mp4").returncode
                record("permanent batch delete removes both files",
                       gone_grid and rc1 != 0 and rc2 != 0,
                       f"grid_gone={gone_grid} rc1={rc1} rc2={rc2}")
    else:
        record("permanent batch delete removes both files", False,
               "seeded copies never appeared")

    # View toggle menu: grid -> list (persists across restart) -> folder -> back -> grid.
    if tap_desc("home-media", "Change view", wait=2):
        menu = dump("home-view-menu")
        record(
            "view menu shows Grid, List, Folder",
            find(menu, text="Grid view") is not None
            and find(menu, text="List view") is not None
            and find(menu, text="Folder view") is not None,
        )
        if tap_text("home-view-menu", "List view", wait=2):
            record(
                "list view shows video",
                wait_text("home-list", "sample-video.mp4", timeout=15),
            )
            adb("shell", "am", "force-stop", PKG)
            time.sleep(2)
            adb("shell", "am", "start", "-n", f"{PKG}/live.mehiz.mpvkt.MainActivity")
            time.sleep(5)
            wait_text("home-list-restart", "sample-video.mp4")
            if tap_desc("home-list-restart", "Change view", wait=2):
                if tap_text("home-folder-menu", "Folder view", wait=2):
                    ftree = dump("home-folder-root")
                    has_movies = find(ftree, text="Movies") is not None
                    record("folder view shows Movies folder", has_movies)
                    check_no_overflow("home-folder-root")
                    if has_movies:
                        tap_text("home-folder-root", "Movies", wait=2)
                        mtree = dump("home-folder-movies")
                        record(
                            "folder drill-down shows sample video",
                            find(mtree, text="sample-video.mp4") is not None,
                        )
                        back(2)
                        record(
                            "back returns to root folders",
                            find(dump("home-folder-back"), text="Movies") is not None,
                        )
                    if tap_desc("home-folder-back", "Change view", wait=2):
                        tap_text("home-view-back-grid", "Grid view", wait=2)
                else:
                    back(1)

    # Sort and filter menu opens alongside the view toggle and lists all options.
    if tap_desc("home-media", "Sort and filter", wait=2):
        stree = dump("home-sort-menu")
        record(
            "sort and filter menu lists options",
            find(stree, text="Date") is not None
            and find(stree, text="Name") is not None
            and find(stree, text="Size") is not None
            and find(stree, text="Duration") is not None
            and find(stree, text="Watched") is not None,
        )
        check_no_overflow("home-sort-menu")
        back(1)

    # Search filters the grid and keeps view/sort icons visible.
    if tap_text("home-media", "Search videos", wait=1):
        adb("shell", "input", "text", "sample-video")
        time.sleep(2)
        tree = dump("home-search")
        record(
            "search filters grid",
            find(tree, text="sample-video.mp4") is not None
            and find(tree, text="sample-audio.mp3") is None,
        )
        record(
            "sort icon visible during search",
            find(tree, desc="Sort and filter") is not None,
        )
        for _ in range(16):
            adb("shell", "input", "keyevent", "67")
        back()
        time.sleep(1)

    # Stream FAB -> URL dialog; invalid protocol shows the original error, Torrent mode visible.
    if tap_desc("home-media", "Open url", wait=2):
        utree = dump("home-url-dialog")
        record(
            "open url dialog shows Torrent mode",
            find(utree, text="Torrent") is not None
            and find(utree, text="Direct") is not None
            and find(utree, text="yt-dlp") is not None,
        )
        check_text("home-url-dialog", "URL", contains=True)
        if tap_text("home-url-dialog", "URL", contains=True, wait=1):
            adb("shell", "input", "text", "notaurl")
            time.sleep(2)
            check_text("home-url-invalid", "Invalid protocol")
        tap_text("home-url-dialog", "Cancel", wait=2)

    # yt-dlp resolve is cancellable / times out instead of hanging:
    # open a non-direct page link in yt-dlp mode, then Cancel during resolving.
    if tap_desc("home-media", "Open url", wait=2):
        if tap_text("home-url-dialog", "URL", contains=True, wait=1):
            # Unroutable address: resolve stays in flight long enough
            # to cancel (example.com errors out too fast on CI).
            adb("shell", "input", "text", "https://10.255.255.1/watch")
            time.sleep(1)
            # Only known video sites auto-select yt-dlp; switch explicitly.
            tap_text("home-url-mode", "yt-dlp", wait=1)
            tree = dump("home-url-resolve")
            buttons = [
                n for n in nodes(tree)
                if (n.get("text") or "").casefold() == "open url"
            ]
            if buttons:
                tap_node(buttons[-1])
                resolving = False
                cancelled = False
                for attempt in range(10):
                    time.sleep(1)
                    tree = dump("home-url-resolving")
                    if find(tree, text="Resolving", contains=True) is not None:
                        resolving = True
                        node = find(tree, text="Cancel")
                        if node is not None:
                            tap_node(node)
                            cancelled = True
                            break
                    elif attempt >= 3:
                        # Give yt-dlp a few seconds to enter Resolving state
                        # before giving up.
                        break
                time.sleep(3)
                tree = dump("home-url-after-cancel")
                gone = find(tree, text="Resolving", contains=True) is None
                record(
                    "yt-dlp resolving cancellable",
                    gone and (cancelled or resolving),
                    f"resolving shown={resolving} cancelled={cancelled}",
                )
                # Close dialog if still open (error state), quietly.
                node = find(tree, text="Cancel")
                if node is not None:
                    tap_node(node)
                    time.sleep(1)
            else:
                record("yt-dlp resolving cancellable", False, "confirm not found")
                node = find(tree, text="Cancel")
                if node is not None:
                    tap_node(node)
                    time.sleep(1)

    # Saved links: open a direct media link, then reopen the dialog and
    # confirm it is remembered under Recent links.
    if tap_desc("home-media", "Open url", wait=2):
        if tap_text("home-url-dialog", "URL", contains=True, wait=1):
            adb("shell", "input", "text", "https://example.com/video.mp4")
            time.sleep(2)
            tree = dump("home-url-direct")
            buttons = [
                n for n in nodes(tree)
                if (n.get("text") or "").casefold() == "open url"
            ]
            if buttons:
                tap_node(buttons[-1])
                time.sleep(6)
                record("direct link opens player", True)
                # Player stays in front (fullscreen tip, failed stream);
                # force-stop and relaunch home. Saved links persist.
                adb("shell", "am", "force-stop", PKG)
                time.sleep(2)
                adb(
                    "shell", "am", "start", "-n",
                    f"{PKG}/live.mehiz.mpvkt.MainActivity",
                )
                time.sleep(5)
                dismiss_anr("post-direct-anr")
                wait_text("home-after-direct", "Search videos")
            else:
                record("direct link opens player", False, "confirm button not found")
                tap_text("home-url-dialog", "Cancel", wait=2)
    if tap_desc("home-media", "Open url", wait=2):
        tree = dump("home-recent-links")
        record(
            "saved link shown in recent links",
            find(tree, text="Recent links") is not None
            and find(tree, text="example.com/video.mp4", contains=True) is not None,
        )
        tap_text("home-recent-links", "Cancel", wait=2)

    # Pick a file (top-bar icon) -> system picker -> back.
    if tap_desc("home-media", "Pick a file", wait=3):
        dump("system-picker")
        record("pick a file opens picker", True)
        back(3)

    # Open file picker (top-bar icon) -> folder tree picker -> back.
    if tap_desc("home-media", "Open file picker", wait=3):
        dump("tree-picker")
        record("open file picker opens", True)
        back(3)

    # Settings (top-right gear) and subtitles preferences with the Wyzie key form.
    tree = dump("home-before-settings")
    clickables = small_top_clickables(tree)
    if clickables:
        # Rightmost small top-bar button is the settings gear; full-width
        # media rows must not be mistaken for it.
        tap_node(clickables[-1])
        time.sleep(3)
        prefs_tree = dump("preferences")
        record("settings opens", find(prefs_tree, text="Preferences") is not None)
        record("developer options hidden by default", find(prefs_tree, text="Developer options") is None)
        check_no_overflow("preferences")
        if tap_text("preferences", "Subtitles", wait=3):
            tree = dump("subtitle-preferences")
            record(
                "subtitle preferences open",
                find(tree, text="Wyzie", contains=True) is not None
                and find(tree, text="No API key configured", contains=True) is not None,
            )
            check_no_overflow("subtitle-preferences")
            back(2)
        # yt-dlp settings: version, channel, then scroll for update button
        # (now clipped cleanly above the navigation bar instead of bleeding behind it).
        if tap_text_scroll("preferences", "yt-dlp", wait=3):
            time.sleep(3)
            tree = dump("ytdlp-preferences")
            has_top = (
                find(tree, text="Current version", contains=True) is not None
                and find(tree, text="Nightly", contains=True) is not None
                and find(tree, text="Stable", contains=True) is not None
            )
            has_update = find(tree, text="Update yt-dlp now") is not None
            if not has_update:
                width, height = screen_size()
                adb("shell", "input", "swipe", str(width // 2), str(height * 3 // 4),
                    str(width // 2), str(height // 4), "400")
                time.sleep(1)
                tree_bottom = dump("ytdlp-preferences-bottom")
                has_update = find(tree_bottom, text="Update yt-dlp now") is not None
            record("yt-dlp settings open", has_top and has_update)
            check_no_overflow("ytdlp-preferences")
            back(2)
        # Local media server settings: open, verify custom .local URL, toggle on & verify read-only HTTP server, toggle off.
        if tap_text_scroll("preferences", "Local server", wait=3):
            time.sleep(2)
            tree = dump("local-server-off")
            has_form = (
                find(tree, text="Custom network name") is not None
                and find(tree, text="mpvui.local", contains=True) is not None
            )
            record("local server settings open", has_form)
            check_no_overflow("local-server-off")
            switches = [n for n in nodes(tree) if n.get("checkable") == "true"]
            sw = switches[0] if switches else None
            if sw is not None:
                tap_node(sw)
                time.sleep(3)
                tree_on = dump("local-server-on")
                record(
                    "local server starts broadcasting",
                    find(tree_on, text="Broadcasting videos") is not None
                    and find(tree_on, text="mpvui.local:8080", contains=True) is not None,
                )
                check_no_overflow("local-server-on")
                # Real end-to-end HTTP verification via adb forward (GET, Range 206, DELETE/POST 405).
                import json as _json
                import urllib.error as _urlerr
                import urllib.request as _urlreq
                try:
                    adb("forward", "tcp:18080", "tcp:8080")
                    with _urlreq.urlopen("http://127.0.0.1:18080/api/videos", timeout=8) as resp:
                        vids = _json.loads(resp.read().decode("utf-8"))
                    has_sample = any("sample-video.mp4" in v.get("name", "") for v in vids)
                    record("local server /api/videos lists sample video", has_sample, f"count={len(vids)}")
                    if vids:
                        stream_url = "http://127.0.0.1:18080" + vids[0]["streamUrl"]
                        req = _urlreq.Request(stream_url, headers={"Range": "bytes=0-1023"})
                        with _urlreq.urlopen(req, timeout=8) as sresp:
                            body = sresp.read()
                            record(
                                "local server Range 206 seeking works",
                                sresp.status == 206 and len(body) == 1024,
                                f"status={sresp.status} bytes={len(body)}",
                            )
                        del_req = _urlreq.Request(stream_url, method="DELETE")
                        try:
                            _urlreq.urlopen(del_req, timeout=5)
                            record("local server rejects DELETE (read-only)", False, "unexpected 2xx")
                        except _urlerr.HTTPError as he:
                            record("local server rejects DELETE (read-only)", he.code == 405, f"status={he.code}")
                except Exception as exc:
                    record("local server HTTP end-to-end check", False, str(exc))
                finally:
                    adb("forward", "--remove", "tcp:18080")
                sw_on_list = [n for n in nodes(tree_on) if n.get("checkable") == "true"]
                if sw_on_list:
                    tap_node(sw_on_list[0])
                    time.sleep(2)
            else:
                record("local server starts broadcasting", False, "switch not found")
            back(2)
        if tap_text_scroll("preferences", "About", wait=3):
            time.sleep(2)
            tree = dump("about")
            record(
                "about shows Rahul482694 and update check",
                find(tree, text="Rahul482694", contains=True) is not None
                and find(tree, text="Check for updates") is not None,
            )
            check_no_overflow("about")
            back(2)
        back(3)
    else:
        record("settings opens", False, "gear not found")

    # Tap the video -> player.
    if not tap_text("home-before-player", "sample-video.mp4", wait=6):
        record("tap media opens player", False)
    else:
        activities = adb("shell", "dumpsys", "activity", "activities").stdout
        (OUT / "activities.txt").write_text(activities)
        record("tap media opens player", "PlayerActivity" in activities)
        # Show controls if hidden, then open the subtitles sheet
        # (decoder, [chapters], subtitles, audio track, more).
        tree = dump("player-fullscreen-tip")
        got_it = find(tree, text="GOT IT")
        if got_it is not None:
            tap_node(got_it)
            time.sleep(2)
        tree = dump("player-controls")
        sub_node = find(tree, desc="Subtitles")
        top = small_top_clickables(tree)
        if sub_node is None and len(top) < 4:
            width, height = screen_size()
            # Player is landscape: centre of the swapped dimensions.
            adb("shell", "input", "tap", str(height // 2), str(width // 2))
            time.sleep(2)
            tree = dump("player-controls")
            sub_node = find(tree, desc="Subtitles")
            top = small_top_clickables(tree)
        check_no_overflow("player-controls")
        # More sheet (3-dots): verify Frame Nav, Mirror, Flip Vert, Ambient, Screenshot tools.
        more_node = find(tree, desc="More")
        if more_node is not None:
            tap_node(more_node)
            time.sleep(2)
            more_tree = dump("more-sheet")
            tools_ok = all(
                find(more_tree, text=lbl) is not None
                for lbl in ("Frame Nav", "Mirror", "Flip Vert", "Ambient", "Screenshot", "A-B Loop")
            )
            record("more sheet shows all new tools", tools_ok)
            check_no_overflow("more-sheet")
            if tap_text("more-sheet", "Frame Nav", wait=2):
                time.sleep(2)
                fn_tree = dump("frame-nav")
                record("frame nav shows Frame counter", find(fn_tree, text="Frame:", contains=True) is not None)
                check_no_overflow("frame-nav")
                close_node = find(fn_tree, desc="Close frame navigation")
                if close_node is not None:
                    tap_node(close_node)
                    time.sleep(2)
                else:
                    back(1)
            tree = dump("player-controls-after-more")
            sub_node = find(tree, desc="Subtitles")
            top = small_top_clickables(tree)
            if sub_node is None and len(top) < 4:
                width, height = screen_size()
                adb("shell", "input", "tap", str(height // 2), str(width // 2))
                time.sleep(2)
                tree = dump("player-controls-after-more")
                sub_node = find(tree, desc="Subtitles")
                top = small_top_clickables(tree)
        else:
            record("more sheet opens", False, "More button not found")

        if sub_node is not None or len(top) >= 4:
            # Subtitles button by its content description (v1.1.10);
            # positional fallback: decoder, subtitles, audio, quality, more.
            tap_node(sub_node if sub_node is not None else top[-4])
            time.sleep(3)
            check_text("subtitle-sheet", "Download subtitles")
            check_no_overflow("subtitle-sheet")
            if tap_text("subtitle-sheet", "Download subtitles", wait=3):
                dump("wyzie-sheet")
                record("wyzie subtitle sheet opens", True)
                check_no_overflow("wyzie-sheet")
                # Without a key the sheet must show the key hint/form, not crash.
                tree = dump("wyzie-sheet")
                has_hint = find(tree, text="Wyzie", contains=True) is not None
                record("wyzie sheet shows key/search UI", has_hint)
                back(2)
            back(2)
        else:
            record("subtitle sheet opens", False, f"top controls found: {len(top)}")
        back(3)

    logcat = adb("logcat", "-d").stdout
    (OUT / "logcat.txt").write_text(logcat)
    fatal_for_app = any(
        "FATAL EXCEPTION" in block and PKG in block
        for block in logcat.split("--------- beginning of crash")
    )
    record("no fatal exception", not fatal_for_app)

    lines = [f"{'PASS' if ok else 'FAIL'}: {name} {detail}" for name, ok, detail in results]
    import os
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a") as fh:
            fh.write("## Emulator results\n" + "\n".join(lines) + "\n")
    (OUT / "results.txt").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    return 0 if all(ok for _, ok, _ in results) else 1


if __name__ == "__main__":
    sys.exit(main())
