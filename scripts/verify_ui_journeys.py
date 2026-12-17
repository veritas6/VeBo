"""Phone user journeys against the dedicated synthetic-data emulator.

Each checkpoint asserts visible state and saves evidence. A passing journey is
not a visual-review or real-account verdict. No live-account scenario runs here.
"""
import argparse
import hashlib
import json
import re
import shlex
import sys
import subprocess
import time
import uuid
from xml.etree import ElementTree
from pathlib import Path

from verify_emulator_matrix import (
    Adb, BOUNDS, HarnessError, PACKAGE, active_ui, app_nodes, app_pids,
    collect_app_logs, dump_ui, find_adb, inspect_ui, launch, logcat_start,
    png_dimensions, screenshot, write_json,
    scroll_viewport,
)

def matching_nodes(xml, label):
    return [node for _, node in app_nodes(xml)
            if label in (node.get("text"), node.get("content-desc"))]


def assert_no_unread_total(xml):
    if any(re.search(r"未读消息\s*\d+\s*条", node.get("content-desc", "")) for _, node in app_nodes(xml)):
        raise HarnessError("unread total remains after bulk acknowledgement")



def switch_nodes(xml, label):
    return [node for _, node in app_nodes(xml)
            if node.get("checkable") == "true" and any(
                child.get("content-desc") == label for child in node.iter("node"))]

def tap_point(xml, label, *, text_only=False):
    nodes = [node for node in matching_nodes(xml, label) if not text_only or node.get("text") == label]
    if len(nodes) != 1:
        raise HarnessError(f"expected exactly one visible control: {label} (found {len(nodes)})")
    match = BOUNDS.fullmatch(nodes[0].get("bounds", ""))
    if not match:
        raise HarnessError(f"invalid bounds for {label}")
    left, top, right, bottom = map(int, match.groups())
    if right <= left or bottom <= top:
        raise HarnessError(f"empty bounds for {label}")
    return (left + right) // 2, (top + bottom) // 2


def clickable_target(xml, label):
    root = ElementTree.fromstring(xml)
    parents = {child: parent for parent in root.iter() for child in parent}
    targets = set()
    for node in root.iter("node"):
        if node.get("package") != PACKAGE or label not in (node.get("text"), node.get("content-desc")):
            continue
        target = node
        while target is not None and target.get("clickable") != "true":
            target = parents.get(target)
        if target is None or target.get("package") != PACKAGE or target.get("enabled") != "true":
            raise HarnessError(f"label has no enabled clickable ancestor: {label}")
        targets.add(target)
    if len(targets) != 1:
        raise HarnessError(f"expected exactly one clickable target: {label} (found {len(targets)})")
    return next(iter(targets)), root, parents


def selected_action(xml, label):
    target, _, _ = clickable_target(xml, label)
    # A merged or unmerged Compose tree may export the selected flag on the label itself.
    states = [node for node in target.iter("node")
              if node is target or label in (node.get("text"), node.get("content-desc"))]
    return target, any(node.get("selected") == "true" or
                       (node.get("checkable") == "true" and node.get("checked") == "true") for node in states)


def node_bounds(node):
    match = BOUNDS.fullmatch(node.get("bounds", ""))
    if not match:
        raise HarnessError("invalid node bounds")
    return tuple(map(int, match.groups()))


def intersect_bounds(a, b):
    return max(a[0], b[0]), max(a[1], b[1]), min(a[2], b[2]), min(a[3], b[3])


def visible_node_bounds(node, parents, viewport=None):
    bounds = node_bounds(node)
    if viewport is not None:
        bounds = intersect_bounds(bounds, viewport)
    ancestor = parents.get(node)
    while ancestor is not None and ancestor.tag == "node":
        bounds = intersect_bounds(bounds, node_bounds(ancestor))
        ancestor = parents.get(ancestor)
    return bounds


def clickable_point(xml, label, viewport=None):
    target, root, parents = clickable_target(xml, label)
    left, top, right, bottom = visible_node_bounds(target, parents, viewport)
    if right <= left or bottom <= top:
        raise HarnessError(f"clickable target outside visible viewport: {label}")
    point = ((left + right) // 2, (top + bottom) // 2)
    # A later independent clickable node at the hit point can cover the target.
    descendants = set(target.iter())
    nodes = list(root.iter("node"))
    for node in nodes[nodes.index(target) + 1:]:
        if node in descendants or node.get("clickable") != "true" or node.get("enabled") != "true":
            continue
        x1, y1, x2, y2 = visible_node_bounds(node, parents)
        if x1 <= point[0] < x2 and y1 <= point[1] < y2:
            raise HarnessError(f"clickable target is obscured: {label}")
    return point


def editable_nodes(xml, description=None, focused=None, text=None):
    # Compose can export the field description on a child of the editable node.
    return [node for _, node in app_nodes(xml)
            if node.get("class") == "android.widget.EditText"
            and (description is None or any(
                child.get("package") == PACKAGE and child.get("content-desc") == description
                for child in node.iter("node")))
            and (focused is None or node.get("focused") == str(focused).lower())
            and (text is None or node.get("text") == text)]


class Journey:
    def __init__(self, adb, directory):
        self.adb = adb
        self.directory = directory
        self.steps = []
        self.fixture_pid = None
        self.fixture_pids = set()
        self.navigation = []
        self.message_read_id = uuid.uuid4().hex

    def require_fixture_foreground(self):
        if self.fixture_pid is None:
            raise HarnessError("no confirmed fixture launch")
        if app_pids(self.adb) != {self.fixture_pid}:
            raise HarnessError("fixture process changed")
        require_app_foreground(self.adb, self.fixture_pid)

    def wait(self, *labels, absent=()):
        deadline = time.monotonic() + 12
        while True:
            xml = active_ui(self.adb)
            if (all(matching_nodes(xml, label) for label in labels)
                    and not any(matching_nodes(xml, label) for label in absent)):
                return xml
            if time.monotonic() >= deadline:
                self.navigation.append({
                    "event": "wait-timeout",
                    "expected_counts": {label: len(matching_nodes(xml, label)) for label in labels},
                    "absent_counts": {label: len(matching_nodes(xml, label)) for label in absent},
                    "more_sheet_visible": bool(matching_nodes(xml, "复制正文") and
                                               matching_nodes(xml, "Close sheet")),
                })
                raise HarnessError("missing expected state: " + ", ".join(labels)
                                   + ("; must be absent: " + ", ".join(absent) if absent else ""))
            time.sleep(0.25)

    def wait_editable(self, description=None, focused=None, text=None):
        deadline = time.monotonic() + 12
        while True:
            nodes = editable_nodes(active_ui(self.adb), description, focused, text)
            if len(nodes) == 1:
                return nodes[0]
            if time.monotonic() >= deadline:
                stage = "focused editable" if focused is True else "entered text" if text is not None else "editable"
                raise HarnessError(f"expected unique {stage} control")
            time.sleep(.25)

    def enter_text(self, text, description=None, input_label=None):
        node = self.wait_editable(description)
        if input_label is not None:
            self.tap(input_label)
        else:
            tap_node(self, node)
        self.wait_editable(description, focused=True)
        self.adb.shell("input", "text", text)
        self.wait_editable(description, text=text)

    def tap(self, label, *, text_only=False):
        x, y = tap_point(self.wait(label), label, text_only=text_only)
        self.navigation.append({"event": "tap", "label": label, "point": [x, y]})
        self.adb.shell("input", "tap", str(x), str(y))

    def back(self):
        self.adb.shell("input", "keyevent", "KEYCODE_BACK")

    def check(self, name, *labels, absent=()):
        xml = self.wait(*labels, absent=absent)
        self.require_fixture_foreground()
        png = screenshot(self.adb)
        self.require_fixture_foreground()
        width, height = png_dimensions(png)
        bounds = inspect_ui(xml, width)
        filename = self.save_checkpoint_png(name, png)
        self.steps.append({"checkpoint": name, "expected": labels, "absent": absent,
                           "screenshot": filename, "sha256": hashlib.sha256(png).hexdigest(),
                           "display": [width, height], **bounds})
        if bounds["horizontal_overflows"]:
            raise HarnessError(f"horizontal overflow at {name}")
        return xml

    def save_checkpoint_png(self, name, png):
        index = 1
        while True:
            filename = f"{name}.png" if index == 1 else f"{name}-{index}.png"
            try:
                with (self.directory / filename).open("xb") as target:
                    target.write(png)
                return filename
            except FileExistsError:
                index += 1

    def start(self, isolated_loopback=False, dm_404=False, fail_once=None, dm_read_stage=None):
        self.fixture_pid = None
        self.launch_since = logcat_start(self.adb)
        self.adb.shell("am", "force-stop", PACKAGE)
        launch(self.adb, isolated_loopback=isolated_loopback, dm_404=dm_404, fail_once=fail_once,
               message_read_id=self.message_read_id if isolated_loopback else None, dm_read_stage=dm_read_stage)
        pid = await_fixture_ready(self.adb, self.launch_since)
        self.wait("全部关注 ▾", "微博", "搜索",
                  absent=("关闭侧栏", "返回", "微博正文", "Close sheet", "选择文字"))
        if app_pids(self.adb) != {pid}:
            raise HarnessError("fixture process changed during launch")
        require_app_foreground(self.adb)
        self.fixture_pid = pid
        self.fixture_pids.add(pid)
        self.navigation.append({"event": "launch-home-ready", "pid": pid})


def require_app_foreground(adb, fixture_pid=None):
    focus = adb.shell("dumpsys", "window")
    if re.search(rf"mCurrentFocus=Window\{{[^\n]*\bu\d+\s+{re.escape(PACKAGE)}/[^\n]*\}}", focus):
        return
    # A Compose DropdownMenu owns a separate, anonymous sub-window on Android 15.
    popup = re.search(r"mCurrentFocus=(Window\{[\da-f]+ u\d+ Pop-Up Window\})", focus)
    if popup and fixture_pid is not None:
        owner = (rf"Window #\d+ {re.escape(popup[1])}:\r?\n"
                 rf"[^\n]*mSession=Session\{{\S+ {int(fixture_pid)}:u\d+\w+\}}[^\n]*\n"
                 rf"[^\n]*\bpackage={re.escape(PACKAGE)}(?:\s|$)")
        if re.search(owner, focus):
            return
    raise HarnessError("app is not the focused window")


def await_fixture_ready(adb, since):
    deadline = time.monotonic() + 12
    while time.monotonic() < deadline:
        pids = app_pids(adb)
        if len(pids) == 1:
            pid = next(iter(pids))
            logs = adb.text("logcat", "-d", "-v", "brief", "-T", since, f"--pid={pid}", "WeiboFixture:D", "*:S")
            if re.search(r"^D/WeiboFixture\(\s*\d+\): fixture_ready\s*$", logs, re.M):
                return pid
        time.sleep(.25)
    raise HarnessError("fixture readiness was not confirmed for launched process")


def dismiss_immersive_prompt(j):
    # Android owns this one-time introduction; never tap arbitrary system dialogs.
    deadline = time.monotonic() + 12
    while time.monotonic() < deadline:
        xml = dump_ui(j.adb)
        nodes = list(ElementTree.fromstring(xml).iter("node"))
        title = [n for n in nodes if n.get("package") == "android" and n.get("resource-id") == "android:id/immersive_cling_title"]
        confirm = [n for n in nodes if n.get("package") == "android" and n.get("resource-id") == "android:id/ok"]
        if len(title) == len(confirm) == 1:
            tap_node(j, confirm[0])
            j.steps.append({"checkpoint": "android-immersive-introduction-dismissed"})
            return
        if any(n.get("package") == PACKAGE and "退出全屏" in (n.get("text"), n.get("content-desc")) for n in nodes):
            return
        time.sleep(.25)
    raise HarnessError("fullscreen did not expose the app controls or known Android introduction")


def drawer(j):
    j.tap("打开侧栏")
    j.check("drawer", "个人资料", "收藏/赞/评论", "浏览历史", "草稿箱", "设置", "切换账号",
            absent=("分组管理", "微博正文"))
    j.tap("关闭侧栏")
    j.check("drawer-closed", "全部关注 ▾", absent=("关闭侧栏",))


def self_profile(j):
    j.tap("打开侧栏")
    j.tap("个人资料")
    j.check("self-profile", "离线影像笔记", "搜索微博", "全部", "原创", "相册", "视频", "赞过", "收藏",
            absent=("草稿箱", "浏览历史", "写微博", "发微博"))
    j.tap("原创")
    j.check("self-original", "原创", "搜索微博")


def groups(j):
    j.tap("全部关注 ▾")
    j.check("group-picker", "切换信息流", "管理分组")
    xml = j.wait("信息流选择面板")
    panel = matching_nodes(xml, "信息流选择面板")
    if len(panel) != 1:
        raise HarnessError("expected one group picker surface")
    left, top, right, bottom = map(int, BOUNDS.fullmatch(panel[0].get("bounds")).groups())
    width, height = png_dimensions(screenshot(j.adb))
    if abs((left + right) / 2 - width / 2) > width * .05 or top < height * .25:
        raise HarnessError("group picker is not horizontally centered or bounded in height")
    x, y = clickable_point(xml, "管理分组")
    j.require_fixture_foreground()
    j.adb.shell("input", "tap", str(x), str(y))
    j.check("group-management", "分组管理", "新建分组")
    j.back()
    j.check("group-return", "全部关注 ▾")


def messages(j):
    j.tap("消息")
    j.check("messages", "私信", "搜索", absent=("关闭侧栏", "我的评论和赞"))
    j.tap("搜索")
    j.check("message-search", "搜索已加载消息")
    j.back()
    j.check("message-search-closed", "私信", "搜索", absent=("搜索已加载消息", "我的评论和赞"))


NOTIFICATION_SAMPLES = {"@我的": "合成提及通知", "评论": "合成评论通知", "赞": "合成点赞通知"}


def notification_expected(xml, category):
    labels = {label for _, node in app_nodes(xml) for label in (node.get("text", ""), node.get("content-desc", ""))}
    title_present = any(re.fullmatch(re.escape(category) + r"(?: \d+)?", label) for label in labels)
    return {"title": title_present, "own_body": NOTIFICATION_SAMPLES[category] in labels,
            "other_bodies_absent": not any(body in labels for kind, body in NOTIFICATION_SAMPLES.items() if kind != category),
            "hub_absent": "私信" not in labels}


def message_categories(j):
    j.check("message-home-before", "全部关注 ▾", "消息", absent=("设置", "返回"))
    j.tap("消息")
    j.check("message-hub", "私信", "推广样本", absent=("我的评论和赞",))
    for title, body in NOTIFICATION_SAMPLES.items():
        xml = j.wait("私信", "推广样本", absent=("我的评论和赞",))
        labels = {label for _, node in app_nodes(xml) for label in (node.get("text", ""), node.get("content-desc", ""))
                  if re.fullmatch(re.escape(title) + r"(?: \d+)?", label)}
        if len(labels) != 1:
            raise HarnessError(f"expected one notification category: {title}")
        label = labels.pop()
        x, y = clickable_point(xml, label)
        j.adb.shell("input", "tap", str(x), str(y))
        others = tuple(value for key, value in NOTIFICATION_SAMPLES.items() if key != title)
        deadline = time.monotonic() + 12
        while True:
            xml = active_ui(j.adb)
            signals = notification_expected(xml, title)
            if all(signals.values()):
                break
            if time.monotonic() >= deadline:
                raise HarnessError(f"notification category {title} did not settle: {signals}")
            time.sleep(.25)
        headers = [label for _, node in app_nodes(xml) for label in (node.get("text", ""),)
                   if re.fullmatch(re.escape(title) + r"(?: \d+)?", label)]
        if len(headers) != 1:
            raise HarnessError(f"ambiguous notification header: {title}")
        j.check("notification-" + title, headers[0], body, absent=("我的评论和赞", *others))
        j.back()
        j.wait("私信", "推广样本", absent=("我的评论和赞",))
    j.tap("推广样本")
    j.check("direct-thread", "推广样本", "合成会话消息", "写私信…")
    j.tap("返回")
    j.check("message-hub-return", "私信", "推广样本", absent=("我的评论和赞",))


def discover(j):
    j.tap("热门")
    j.check("discover", "搜索用户和微博", "热搜榜")


def settings(j):
    drawer_page(j, "设置")
    j.check("settings-directory", "账号与安全", "账号管理", "隐私设置", "消息设置", "屏蔽设置", "使用体验", "外观",
            "阅读与浏览", "媒体与保存", "数据与帮助", "关于与帮助",
            absent=("草稿箱", "浏览历史", "好友分组管理", "分组管理", "清理图片缓存", "图片与离线缓存"))
    scroll_to_clickable(j, "外观")
    j.check("settings-appearance", "外观", "显示模式", "返回", absent=("主题色板",))


def privacy_message_settings(j):
    j.tap("打开侧栏")
    j.tap("设置")
    overview = j.check("privacy-message-blocking-directory", "隐私设置", "消息设置", "屏蔽设置",
                       absent=("草稿箱", "浏览历史", "好友分组管理"))
    positions = [node_bounds(clickable_target(overview, title)[0]) for title in ("隐私设置", "消息设置", "屏蔽设置")]
    if not positions[0][1] < positions[1][1] < positions[2][1]:
        raise HarnessError("privacy, message and blocking settings are not adjacent in order")
    scroll_to_clickable(j, "隐私设置")
    j.check("privacy-settings", "隐私设置", "本机设置", "记录搜索历史", "返回",
            absent=("账号隐私设置 · 微博网页", "账号隐私保护 · 官方帮助", "微博客户端 → 我 → 设置 → 隐私设置"))
    j.tap("返回")
    j.wait("设置", "隐私设置", "消息设置", "屏蔽设置")
    scroll_to_clickable(j, "消息设置")
    j.check("message-settings", "消息设置", "本机设置", "隐藏订阅号", "私信回车发送")
    label = "私信回车发送"
    node = scroll_to(j, label, description=True)
    original = node.get("checked") == "true"
    try:
        set_switch(j, label, not original)
        j.check("message-setting-changed", label)
    finally:
        set_switch(j, label, original)
    note = "仅影响本机显示与输入，不改变微博通知设置。"
    scroll_to(j, note)
    j.check("message-settings-local", note, absent=("账号消息设置 · 微博网页", "账号消息设置 · 官方帮助",
                                                   "@消息接收 · 官方帮助", "未关注人私信 · 官方帮助"))
    j.tap("返回")
    returned = j.wait("设置", "隐私设置", "消息设置", "屏蔽设置")
    if [node_bounds(clickable_target(returned, title)[0]) for title in ("隐私设置", "消息设置", "屏蔽设置")] != positions:
        raise HarnessError("settings directory scroll position changed after returning")
    scroll_to_clickable(j, "屏蔽设置")
    j.check("blocking-settings", "屏蔽设置", "本机设置", "屏蔽规则",
            absent=("账号屏蔽微博 · 官方帮助", "账号屏蔽用户 · 官方帮助"))
    scroll_to_clickable(j, "屏蔽规则")
    j.check("local-blocking-rules", "本机屏蔽规则", "本机黑名单", absent=("本地屏蔽规则",))
    j.tap("本机黑名单")
    j.check("local-blocked-users", "本机黑名单用户 ID", "暂无本机黑名单")
    j.tap("返回")
    j.wait("屏蔽设置", "返回")
    j.tap("返回")
    j.wait("设置", "返回")


def hide_hot(j):
    original = bool(matching_nodes(j.wait("微博", "消息"), "热门"))
    j.tap("打开侧栏")
    j.tap("设置")
    scroll_to_clickable(j, "阅读与浏览")
    tap_node(j, scroll_to(j, "热门入口"))
    j.tap("隐藏")
    try:
        time.sleep(1)
        j.start()
        j.check("hot-hidden", "微博", "消息", absent=("热门",))
        j.tap("搜索")
        j.check("search-still-available", "搜索用户和微博")
    finally:
        if original:
            j.start()
            j.tap("打开侧栏")
            j.tap("设置")
            scroll_to_clickable(j, "阅读与浏览")
            tap_node(j, scroll_to(j, "热门入口"))
            j.tap("显示")
            time.sleep(1)
            j.start()
            j.check("hot-restored", "热门")


def dock_motion(j):
    label = "滚动时保持浮岛显示"
    j.tap("打开侧栏")
    j.tap("设置")
    scroll_to_clickable(j, "阅读与浏览")
    original = scroll_to(j, label, description=True).get("checked") == "true"
    try:
        set_switch(j, label, False)
        time.sleep(1)
        j.start()
        width, height = png_dimensions(screenshot(j.adb))
        remote = "/data/local/tmp/weibo-dock-motion.mp4"
        recording = subprocess.Popen([*j.adb.command, "shell", "screenrecord", "--time-limit", "22", remote],
                                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            time.sleep(1)
            j.check("dock-before", "微博", "消息")
            j.adb.shell("input", "swipe", str(width // 2), str(int(height * .72)),
                        str(width // 2), str(int(height * .36)), "650")
            j.check("dock-hidden", "全部关注 ▾", absent=("微博", "消息"))
            j.adb.shell("input", "swipe", str(width // 2), str(int(height * .36)),
                        str(width // 2), str(int(height * .55)), "450")
            j.check("dock-shown", "微博", "消息")
        finally:
            try:
                if recording.wait(timeout=25) != 0:
                    raise HarnessError("screen recording failed")
                j.adb.text("pull", remote, str(j.directory / "dock-motion.mp4"))
            finally:
                if recording.poll() is None:
                    recording.kill()
                    recording.wait()
                j.adb.shell("rm", "-f", remote)
    finally:
        if original:
            j.start()
            j.tap("打开侧栏")
            j.tap("设置")
            scroll_to_clickable(j, "阅读与浏览")
            set_switch(j, label, True)
            time.sleep(1)
            j.start()


def hide_hot_search(j):
    label = "搜索页隐藏热搜"
    j.tap("打开侧栏")
    j.tap("设置")
    scroll_to_clickable(j, "阅读与浏览")
    original = scroll_to(j, label, description=True).get("checked") == "true"
    try:
        set_switch(j, label, True)
        time.sleep(1)
        j.start()
        j.tap("搜索")
        j.check("hot-search-hidden", "搜索用户和微博", absent=("热搜榜", "热门动态"))
        j.start()
        search_fixture(j, "portraitfixture", "竖图验收 portraitfixture")
        j.check("search-result", "竖图验收 portraitfixture")
    finally:
        if not original:
            j.start()
            j.tap("打开侧栏")
            j.tap("设置")
            scroll_to_clickable(j, "阅读与浏览")
            set_switch(j, label, False)
            time.sleep(1)
            j.start()
            j.tap("搜索")
            j.check("hot-search-restored", "热搜榜")


def gif_policy(j):
    from io import BytesIO
    try:
        from PIL import Image
    except ImportError:
        raise HarnessError("GIF pixel verification requires Pillow") from None

    label = "列表自动播放动图"
    body = "动图验收 giffixture"
    j.tap("打开侧栏")
    j.tap("设置")
    scroll_to_clickable(j, "媒体与保存")
    original = scroll_to(j, label, description=True).get("checked") == "true"
    try:
        for animate in (False, True):
            set_switch(j, label, animate)
            time.sleep(1)
            j.start()
            search_fixture(j, "giffixture", body)
            xml = j.wait(body, "查看图片 1")
            point = tap_point(xml, "查看图片 1")
            time.sleep(1)
            frames = []
            for _ in range(8):
                with Image.open(BytesIO(screenshot(j.adb))) as frame:
                    pixel = frame.convert("RGB").getpixel(point)
                # Synthetic blue and orange are far enough apart to tolerate rendering.
                if pixel[2] > pixel[0] + 60:
                    frames.append("blue")
                elif pixel[0] > pixel[2] + 60:
                    frames.append("orange")
                else:
                    raise HarnessError("GIF did not decode into a known fixture frame")
                time.sleep(.18)
            j.check("gif-animated" if animate else "gif-static", body, "查看图片 1")
            j.steps[-1]["observed_frames"] = frames
            if (len(set(frames)) == 2) != animate:
                raise HarnessError("GIF frames did not match the autoplay preference")
            j.start()
            j.tap("打开侧栏")
            j.tap("设置")
            scroll_to_clickable(j, "媒体与保存")
    finally:
        j.start()
        j.tap("打开侧栏")
        j.tap("设置")
        scroll_to_clickable(j, "媒体与保存")
        set_switch(j, label, original)


def comment_like(j):
    body = "两段 AVC 测试画面。第一段是动态彩色图样，第二段是静态彩条。[开拍] #视频样本#"
    comment = "第二段是彩条，分辨率和第一段不同。"
    search_fixture(j, "AVC", body)
    j.tap(body)
    scroll_to(j, comment)
    def count(node):
        values = [int(child.get("text")) for child in node.iter("node")
                  if child.get("text", "").isdigit()]
        if len(values) > 1:
            raise HarnessError("ambiguous comment like count")
        return values[0] if values else 0


    def target():
        xml = j.wait(comment)
        _, y = tap_point(xml, comment)
        candidates = []
        for _, node in app_nodes(xml):
            if node.get("clickable") != "true" or not any(
                    child.get("content-desc") == "点赞" for child in node.iter("node")):
                continue
            _, top, _, bottom = map(int, BOUNDS.fullmatch(node.get("bounds")).groups())
            if top > y and bottom > top:
                candidates.append((top, node))
        if not candidates:
            raise HarnessError("comment like button not visible below comment")
        return min(candidates, key=lambda item: item[0])[1]

    def require_count(expected):
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            if count(target()) in expected:
                return
            time.sleep(.25)
        raise HarnessError("comment like count did not change as expected")

    node = target()
    original = count(node)
    j.check("comment-before", comment)
    try:
        tap_node(j, node)
        require_count({original + 1, original - 1})
        j.check("comment-toggled", comment)
    finally:
        node = target()
        if count(node) != original:
            tap_node(j, node)
        require_count({original})
        j.check("comment-restored", comment)

FIXTURE_BODIES = (
    "静态封面和动态片段使用同一个焦点。", "第一次离线后的新微博。[开拍]",
    "继续浏览时可发现待补齐的时间线断层。", "这个边界之前还有一页微博。", "补齐页里的短句。",
    "早上好，[开拍] [期待]。今天先读两条。", "第一页到这里结束，下一页从更早的样本开始。",
    "两段 AVC 测试画面。第一段是动态彩色图样，第二段是静态彩条。[开拍] #视频样本#",
    "这是翻页后的第一条微博。[期待]", "九宫格的离线样本。", "这条转发引用了已删除的微博。",
    "四图宫格的离线样本。", "离线时间线到这里结束。",
    "一段长文的开头。把收藏过的阅读片段放到一起，[期待] 后面还有两段。 selectionfixture",
)


def visible_fixture_body(xml):
    for label in FIXTURE_BODIES:
        if len(matching_nodes(xml, label)) == 1:
            return label
    raise HarnessError("no known synthetic post visible; return to the fixture feed")


def focused_fixture_body(xml, height):
    candidates = [(abs(tap_point(xml, label)[1] - height / 2), label)
                  for label in FIXTURE_BODIES if len(matching_nodes(xml, label)) == 1]
    if not candidates:
        raise HarnessError("no known fixture post is visible at the reading position")
    return min(candidates)[1]


def detail(j):
    body = "竖图验收 portraitfixture"
    search_fixture(j, "portraitfixture", body)
    j.tap(body)
    j.check("detail", "微博正文", body, "写评论…")
    j.tap("写评论…")
    j.check("reply-expanded", "评论内容", "发送")
    j.adb.shell("input", "text", "draftprobe")
    j.wait("draftprobe")
    j.tap("收起")
    j.check("reply-draft-collapsed", "草稿：draftprobe")
    j.tap("草稿：draftprobe")
    j.check("reply-draft-restored", "评论内容", "draftprobe", "发送")
    j.adb.shell("input", "keyevent", "KEYCODE_MOVE_END")
    j.adb.shell("input", "keyevent", *(["KEYCODE_DEL"] * len("draftprobe")))
    j.wait("写评论…")
    j.tap("收起")
    j.check("reply-draft-cleared", "写评论…")


def standard_copy_target(xml):
    root = ElementTree.fromstring(xml)
    parents = {child: parent for parent in root.iter() for child in parent}
    targets = set()
    for node in root.iter("node"):
        if (node.get("package") not in (PACKAGE, "android")
                or node.get("resource-id") != "android:id/floating_toolbar_menu_item_text"
                or node.get("text") not in ("Copy", "复制")):
            continue
        target = node
        while target is not None and target.get("clickable") != "true":
            target = parents.get(target)
        if (target is None or target.get("package") != node.get("package")
                or target.get("enabled") != "true"):
            raise HarnessError("standard copy action is not enabled")
        targets.add(target)
    if len(targets) > 1:
        raise HarnessError("ambiguous Android copy action")
    return next(iter(targets), None)


def copy_selected_text(j):
    # The framework floating toolbar is not always exported in the active XML.
    # Do not guess a coordinate or click another app's identically named action.
    j.require_fixture_foreground()
    target = standard_copy_target(dump_ui(j.adb))
    j.require_fixture_foreground()
    if target is None:
        j.adb.shell("input", "keyevent", "KEYCODE_COPY")
        j.navigation.append({"event": "selection-copy", "method": "android-copy-key"})
    else:
        left, top, right, bottom = node_bounds(target)
        if right <= left or bottom <= top:
            raise HarnessError("empty Android copy action bounds")
        tap_node(j, target)
        j.navigation.append({"event": "selection-copy", "method": "android-floating-toolbar"})


def wait_clipboard_overlay_clear(j):
    # Clipboard preview is a non-focusable system window and may intercept an
    # otherwise valid underlying Compose hit point. Wait for its removal.
    deadline = time.monotonic() + 15
    clear_since = None
    while time.monotonic() < deadline:
        j.require_fixture_foreground()
        windows = j.adb.shell("dumpsys", "window", "windows")
        if re.search(r"^\s*Window #\d+ Window\{[^\n]*\bClipboardOverlay\b[^\n]*\}", windows, re.M):
            clear_since = None
        elif clear_since is None:
            clear_since = time.monotonic()
        elif time.monotonic() - clear_since >= 1:
            return
        time.sleep(.25)
    raise HarnessError("Android clipboard overlay did not clear")


def read_comment_clipboard(j, expected, checkpoint):
    wait_clipboard_overlay_clear(j)
    j.require_fixture_foreground()
    j.tap("写评论…")
    # The comment semantics label is a sibling of the actual EditText.
    field = j.wait_editable(focused=True, text="")
    xml = j.wait("评论内容")
    labels = matching_nodes(xml, "评论内容")
    if len(labels) != 1 or node_bounds(field) != node_bounds(labels[0]):
        raise HarnessError("clipboard reader is not the comment editor")
    j.require_fixture_foreground()
    j.adb.shell("input", "keyevent", "KEYCODE_PASTE")
    j.wait_editable(focused=True, text=expected)
    j.check(checkpoint, "评论内容", expected)
    # MOVE_END stops at the end of a visual line. Select the entire verified paste, including line breaks.
    j.require_fixture_foreground()
    j.adb.shell("input", "keycombination", "KEYCODE_CTRL_LEFT", "KEYCODE_A")
    j.adb.shell("input", "keyevent", "KEYCODE_DEL")
    j.wait_editable(focused=True, text="")
    j.tap("收起")
    j.check(f"{checkpoint}-reader-cleared", "写评论…")


def text_selection(j):
    preview = "一段长文的开头。把收藏过的阅读片段放到一起，[期待] 后面还有两段。 selectionfixture"
    tail = "selectiontail"
    expected_full = (
        "一段长文的开头。[期待]\n"
        "离开常读列表之后，翻页游标帮助我们继续上次的阅读。\n"
        "这一段专用于验证长文解析和 HTML 换行。\n"
        "摘要之外的阅读记录：链接 https://example.test/item [期待] 保留原文。\n"
        "selectiontail"
    )
    search_fixture(j, "selectionfixture", preview)
    j.check("text-preview", preview, "展开全文", absent=(tail,))
    j.tap("展开全文")
    j.wait("微博正文")
    j.tap("更多")
    j.check("text-share-menu", "复制正文", "分享", absent=("选择文字", "打开网页"))
    j.tap("复制正文")
    j.check("text-full-copy-notice", "微博正文", "已复制全文")
    # Verify a different clipboard value immediately before the partial copy.
    # A stale clipboard containing the selected tail must not make the test pass.
    read_comment_clipboard(j, expected_full, "text-full-copied")
    deadline = time.monotonic() + 12
    while True:
        xml = active_ui(j.adb)
        nodes = [node for _, node in app_nodes(xml) if node.get("text") == expected_full]
        if len(nodes) == 1:
            break
        if time.monotonic() >= deadline:
            raise HarnessError("expanded long text does not match the expected full text")
        time.sleep(.25)
    full = nodes[0].get("text")
    j.check("text-expanded", "微博正文", full)
    left, top, right, bottom = node_bounds(nodes[0])
    # The fixture ends in a distinct ASCII word on its own line. Require the
    # actual clipboard round-trip below, not just a visible selection toolbar.
    x = left + (right - left) // 20
    y = bottom - max(8, (bottom - top) // 18)
    j.adb.shell("input", "swipe", str(x), str(y), str(x), str(y), "800")
    copy_selected_text(j)
    read_comment_clipboard(j, tail, "text-partial-copied")


def reverse_refresh(j):
    xml = j.wait("全部关注 ▾")
    original = "↓正序" if matching_nodes(xml, "↓正序") else "↑逆序"
    if original == "↓正序":
        j.tap(original)
    try:
        width, height = png_dimensions(screenshot(j.adb))
        # Move slightly toward older posts; an explicit dock reselect refreshes without jumping.
        j.adb.shell("input", "swipe", str(width // 2), str(int(height * .35)),
                    str(width // 2), str(int(height * .65)), "650")
        xml = j.wait("↑逆序")
        body = focused_fixture_body(xml, height)
        j.check("reverse-before", "↑逆序", body)
        x, y = tap_point(j.wait("微博"), "微博")
        since = logcat_start(j.adb)
        j.adb.shell(f"input tap {x} {y}; input tap {x} {y}")
        deadline = time.monotonic() + 12
        while True:
            events = j.adb.text("logcat", "-d", "-v", "brief", "-T", since, "-s", "WeiboFixture:D")
            if "timeline_refresh" in events:
                break
            if time.monotonic() >= deadline:
                raise HarnessError("double tap did not request a fixture refresh")
            time.sleep(.25)
        j.check("reverse-after-refresh", "↑逆序", body)
        if events.count("timeline_refresh") != 1:
            raise HarnessError("double tap requested more than one refresh")
        j.start()
        j.check("reverse-after-restart", "↑逆序", body)
    finally:
        if original == "↓正序":
            j.tap("↑逆序")
            j.wait(original)


def reverse_insert(j):
    anchor_candidates = {
        "1001": "第一页到这里结束，下一页从更早的样本开始。",
        "1002": "早上好，[开拍] [期待]。今天先读两条。",
        "1003": "静态封面和动态片段使用同一个焦点。",
    }
    new_body = "第一次离线后的新微博。[开拍]"
    j.wait("↓正序", absent=(new_body,))
    # The initial page contains the newest video; switching while it is visible
    # enters the reverse reading direction without touching the existing cache.
    j.wait(FIXTURE_BODIES[7])
    initial_events = j.adb.text("logcat", "-d", "-v", "brief", "-T", j.launch_since, "-s", "WeiboFixture:D")
    initial_batches = [line.split("isolated_feed_ids=", 1)[1].strip().split(",")
                       for line in initial_events.splitlines() if "isolated_feed_ids=" in line]
    if not any(set(ids) == {"1001", "1002", "1003", "1004", "1005"} for ids in initial_batches):
        raise HarnessError("isolated initial page did not contain exactly the five non-ad friends-1 posts")
    if any("1016" in ids for ids in initial_batches):
        raise HarnessError("1016 already existed before refresh")
    j.steps.append({"initial_ids": ["1001", "1002", "1003", "1004", "1005"], "absent_id": "1016"})
    j.tap("↓正序")
    xml = j.wait("↑逆序", absent=(new_body,))
    width, height = png_dimensions(screenshot(j.adb))
    for _ in range(8):
        candidates = [(abs(tap_point(xml, body)[1] - height // 2), sid, body)
                      for sid, body in anchor_candidates.items()
                      if len(matching_nodes(xml, body)) == 1]
        if candidates and matching_nodes(xml, "微博"):
            _, anchor_id, body = min(candidates)
            break
        j.adb.shell("input", "swipe", str(width // 2), str(int(height * .30)),
                    str(width // 2), str(int(height * .63)), "650")
        xml = j.wait("↑逆序", absent=(new_body,))
    else:
        raise HarnessError("no original anchor and visible dock")
    j.check("insert-before", "↑逆序", body, absent=(new_body,))
    before = tap_point(j.wait(body), body)[1]
    x, y = tap_point(j.wait("微博"), "微博")
    since = logcat_start(j.adb)
    j.adb.shell(f"input tap {x} {y}; input tap {x} {y}")
    deadline = time.monotonic() + 12
    while True:
        events = j.adb.text("logcat", "-d", "-v", "brief", "-T", since, "-s", "WeiboFixture:D")
        committed = [line.split("isolated_feed_ids=", 1)[1].strip().split(",")
                     for line in events.splitlines() if "isolated_feed_ids=" in line]
        if any("1016" in ids and anchor_id in ids for ids in committed):
            break
        if time.monotonic() >= deadline:
            raise HarnessError("refresh never rendered newly inserted 1016 alongside the anchor")
        time.sleep(.25)
    j.check("insert-after", "↑逆序", body)
    after = tap_point(j.wait(body), body)[1]
    j.steps.append({"anchor_id": anchor_id, "new_id": "1016", "before_y_px": before,
                    "after_y_px": after, "delta_y_px": after - before})
    if before != after:
        raise HarnessError(f"anchor {anchor_id} moved by {after - before}px after insertion")
    if events.count("timeline_refresh") != 1:
        raise HarnessError("expected exactly one refresh request")
    for _ in range(10):
        xml = j.wait("↑逆序")
        if matching_nodes(xml, new_body):
            j.check("insert-new-above", "↑逆序", new_body)
            return
        j.adb.shell("input", "swipe", str(width // 2), str(int(height * .28)),
                    str(width // 2), str(int(height * .75)), "550")
    raise HarnessError("new 1016 was not reachable by scrolling toward the physical top")


def reading_content_positions(card, viewport):
    # UiAutomator clips reported bounds. A node touching either viewport edge
    # cannot establish its original position, even if its clipped box is unchanged.
    candidates = {}
    for node in card.iter("node"):
        if node.get("package") != PACKAGE:
            continue
        text = node.get("text", "")
        desc = node.get("content-desc", "")
        if text in FIXTURE_BODIES:
            label = f"正文:{text}"
        elif re.fullmatch(r"(?:查看图片|播放视频|播放实况)(?: \d+(?:/\d+)?)?", desc):
            label = f"媒体:{desc}"
        else:
            continue
        bounds = node_bounds(node)
        if viewport[1] < bounds[1] < bounds[3] < viewport[3]:
            candidates.setdefault(label, set()).add(bounds)
    # Repeated labels at different locations do not identify a unique content node.
    return {label: (bounds[1] + bounds[3]) / 2
            for label, boxes in candidates.items() if len(boxes) == 1
            for bounds in boxes}


def reading_layout(xml):
    viewport = scroll_viewport(xml, PACKAGE)
    center = (viewport[1] + viewport[3]) / 2
    cards = {}
    content = {}
    for _, node in app_nodes(xml):
        match = re.fullmatch(r"(?:[^:]+:id/)?fixture_post_(\d+)", node.get("resource-id", ""))
        if not match:
            continue
        bounds = intersect_bounds(node_bounds(node), viewport)
        if bounds[2] <= bounds[0] or bounds[3] <= bounds[1]:
            continue
        if match[1] in cards:
            raise HarnessError("duplicate fixture post identity")
        cards[match[1]] = bounds
        content[match[1]] = reading_content_positions(node, viewport)
    if not cards:
        raise HarnessError("no identified fixture cards in reading viewport")
    focused = min(cards, key=lambda sid: (abs(center - min(max(center, cards[sid][1]), cards[sid][3])),
                                         abs(center - (cards[sid][1] + cards[sid][3]) / 2), sid))
    return {"viewport": viewport, "cards": cards, "anchor_id": focused,
            "anchor_bounds": cards[focused], "anchor_content_y": content[focused]}


def assert_reading_anchor(before, after):
    if before["anchor_id"] != after["anchor_id"]:
        raise HarnessError(f"reading focus changed: {before['anchor_id']} -> {after['anchor_id']}")
    old, new = before["anchor_bounds"], after["anchor_bounds"]
    old_viewport, new_viewport = before["viewport"], after["viewport"]
    tolerance = max(2, round((old_viewport[3] - old_viewport[1]) * .01))
    old_y, new_y = (old[1] + old[3]) / 2, (new[1] + new[3]) / 2
    if abs((new_y - new_viewport[1]) - (old_y - old_viewport[1])) > tolerance:
        raise HarnessError(f"reading anchor {before['anchor_id']} shifted by {new_y - old_y:g}px")
    common = before["anchor_content_y"].keys() & after["anchor_content_y"].keys()
    if not common:
        raise HarnessError("reading anchor has no shared unclipped body or media position")
    for label in sorted(common):
        old_y = before["anchor_content_y"][label] - old_viewport[1]
        new_y = after["anchor_content_y"][label] - new_viewport[1]
        if abs(new_y - old_y) > tolerance:
            raise HarnessError(f"reading anchor {before['anchor_id']} content shifted by {new_y - old_y:g}px: {label}")


def reading_checkpoint(j, direction, name):
    # Require consecutive equal real layout samples, not only an updated header.
    deadline = time.monotonic() + 15
    previous = None
    while time.monotonic() < deadline:
        j.require_fixture_foreground()
        xml = active_ui(j.adb)
        if matching_nodes(xml, direction):
            layout = reading_layout(xml)
            if layout == previous:
                png = screenshot(j.adb)
                j.require_fixture_foreground()
                (j.directory / f"{name}.png").write_bytes(png)
                (j.directory / f"{name}.xml").write_bytes(xml)
                j.steps.append({"checkpoint": name, "direction": direction, **layout,
                                "screenshot": f"{name}.png", "xml": f"{name}.xml",
                                "sha256": hashlib.sha256(png).hexdigest()})
                return layout
            previous = layout
        else:
            previous = None
        time.sleep(.5)
    raise HarnessError(f"reading layout did not settle in {direction}")


def reading(j):
    xml = j.wait("全部关注 ▾")
    current = "↓正序" if matching_nodes(xml, "↓正序") else "↑逆序"
    opposite = "↑逆序" if current == "↓正序" else "↓正序"
    # Scroll inside the real viewport to avoid testing only the list boundary.
    left, top, right, bottom = scroll_viewport(xml, PACKAGE)
    x, height = (left + right) // 2, bottom - top
    start, end = (0.72, 0.30) if current == "↓正序" else (0.30, 0.72)
    j.adb.shell("input", "swipe", str(x), str(top + int(height * start)),
                str(x), str(top + int(height * end)), "650")
    before = reading_checkpoint(j, current, "reading-before")
    j.tap(current)
    try:
        switched = reading_checkpoint(j, opposite, "reading-switched")
        assert_reading_anchor(before, switched)
        j.tap(opposite)
        restored = reading_checkpoint(j, current, "reading-restored")
        assert_reading_anchor(switched, restored)
    except HarnessError:
        capture = {}
        capture_failure(j, capture, "reading-before-cleanup")
        j.steps.append({"checkpoint": "reading-before-cleanup", **capture})
        raise
    finally:
        j.require_fixture_foreground()
        xml = active_ui(j.adb)
        if matching_nodes(xml, opposite):
            j.tap(opposite)
            j.wait(current)


def search_fixture(j, query, body):
    j.navigation.append({"event": "search-home-before", "query": query})
    xml = j.wait("全部关注 ▾", "搜索", absent=("返回", "微博正文", "关闭侧栏", "Close sheet", "选择文字"))
    # Keep strict semantic uniqueness, and hit the enabled clickable target rather
    # than a label's bounds (which need not be the actual control).
    tap_point(xml, "搜索")
    x, y = clickable_point(xml, "搜索")
    j.require_fixture_foreground()
    j.navigation.append({"event": "search-tap", "query": query, "point": [x, y],
                         "target_bounds": node_bounds(clickable_target(xml, "搜索")[0])})
    j.adb.shell("input", "tap", str(x), str(y))
    # The standalone search page has a back affordance, not the home dock.
    j.wait("返回", "搜索用户和微博", absent=("全部关注 ▾", "微博", "热门", "Close sheet", "选择文字"))
    j.require_fixture_foreground()
    j.navigation.append({"event": "search-route-confirmed", "query": query})
    # Compose exports the hint on a separate View, not on the EditText itself.
    # The standalone search page is already asserted above; require its sole input.
    j.enter_text(query)
    # Wait for Compose to commit the query before submitting via a visible action.
    j.tap("搜索当前关键词")
    xml = j.wait(body)
    j.navigation.append({"event": "search-result-confirmed", "query": query})
    return xml


def portrait(j):
    body = "竖图验收 portraitfixture"
    search_fixture(j, "portraitfixture", body)
    j.check("portrait", body, "已认证", "查看图片 1")
    # Image decode may refine the aspect ratio; wait for the visible portrait bounds.
    deadline = time.monotonic() + 10
    while True:
        xml = j.wait(body, "查看图片 1")
        nodes = matching_nodes(xml, "查看图片 1")
        if len(nodes) != 1:
            raise HarnessError("expected a single portrait preview")
        left, top, right, bottom = map(int, BOUNDS.fullmatch(nodes[0].get("bounds")).groups())
        _, height = png_dimensions(screenshot(j.adb))
        if 0 < right-left < bottom-top <= height * 0.32:
            j.check("portrait-decoded", body, "已认证", "查看图片 1")
            return
        if time.monotonic() >= deadline:
            raise HarnessError("single portrait did not stay within 32% of the phone viewport")


def repost_media(j):
    body = "重复视频验收 repostfixture"
    search_fixture(j, "repostfixture", body)
    xml = j.check("repost-media", body, "转发中的原视频", "播放视频")
    if len(matching_nodes(xml, "播放视频")) != 1:
        raise HarnessError("repost and original must render exactly one shared video")


def public_profile(j):
    search_fixture(j, "repostfixture", "重复视频验收 repostfixture")
    j.tap("离线测试员")
    j.check("public-profile", "离线测试员", "搜索微博", "全部", "原创", "相册", "视频", absent=("赞过",))
    j.tap("相册")
    j.check("public-album", "相册", "搜索微博")


def scroll_to(j, label, description=False, attempts=16):
    width, height = png_dimensions(screenshot(j.adb))
    for _ in range(attempts):
        xml = active_ui(j.adb)
        nodes = switch_nodes(xml, label) if description else matching_nodes(xml, label)
        for node in nodes:
            left, top, right, bottom = map(int, BOUNDS.fullmatch(node.get("bounds")).groups())
            if right > left and height * .11 <= top < bottom <= height * .90 and bottom - top >= 24:
                return node
        j.adb.shell("input", "swipe", str(width // 2), str(int(height * .72)),
                    str(width // 2), str(int(height * .40)), "600")
    raise HarnessError(f"could not scroll to {label}")


def scroll_to_clickable(j, label, attempts=16):
    # Settings has a non-scrolling header and a separate LazyColumn viewport.
    for _ in range(attempts):
        xml = active_ui(j.adb)
        # A complete short directory is not a scrollable list in UiAutomator.
        try:
            viewport = scroll_viewport(xml, PACKAGE)
        except HarnessError:
            if not matching_nodes(xml, label):
                raise
            viewport = None
        if matching_nodes(xml, label):
            try:
                x, y = clickable_point(xml, label, viewport)
            except HarnessError as error:
                if not (str(error).startswith("clickable target outside") or str(error).startswith("clickable target is obscured")):
                    raise
            else:
                j.adb.shell("input", "tap", str(x), str(y))
                return
        if viewport is None:
            raise HarnessError(f"could not reach unobscured clickable target: {label}")
        left, top, right, bottom = viewport
        x = (left + right) // 2
        height = bottom - top
        j.adb.shell("input", "swipe", str(x), str(top + 3 * height // 4),
                    str(x), str(top + height // 3), "600")
    raise HarnessError(f"could not reach unobscured clickable target: {label}")


def tap_node(j, node):
    left, top, right, bottom = map(int, BOUNDS.fullmatch(node.get("bounds")).groups())
    j.adb.shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2))


def set_switch(j, label, enabled):
    node = scroll_to(j, label, description=True)
    expected = str(enabled).lower()
    if node.get("checked") != expected:
        tap_node(j, node)
    deadline = time.monotonic() + 8
    while True:
        nodes = switch_nodes(active_ui(j.adb), label)
        if len(nodes) == 1 and nodes[0].get("checked") == expected:
            return
        if time.monotonic() >= deadline:
            raise HarnessError(f"setting did not change: {label}")
        time.sleep(.25)


def hot_preview(j):
    label = "热门动态显示评论预览入口"
    j.tap("打开侧栏")
    j.tap("设置")
    scroll_to_clickable(j, "阅读与浏览")
    switch = scroll_to(j, label, description=True)
    original = switch.get("checked") == "true"
    if not original:
        set_switch(j, label, True)
        # Allow the asynchronously persisted preference to survive force-stop.
        time.sleep(1)
    try:
        j.start()
        j.tap("热门")
        j.tap("热门动态")
        j.wait("搜索用户和微博")
        preview = scroll_to(j, "查看热门评论")
        tap_node(j, preview)
        j.check("hot-comment-expanded", "收起评论预览")
        deadline = time.monotonic() + 12
        while True:
            xml = active_ui(j.adb)
            labels = [node.get("text", "") for _, node in app_nodes(xml)]
            if "暂无评论" in labels or any("：" in text and "第二段是彩条" in text for text in labels):
                break
            if time.monotonic() >= deadline:
                raise HarnessError("comment preview did not return a fixture result")
            time.sleep(.25)
        j.check("hot-comment-result", "收起评论预览")
        j.tap("收起评论预览")
    except HarnessError as error:
        evidence = {"checkpoint": "before-preview-preference-restore", "error": str(error)}
        capture_failure(j, evidence, prefix="preview-failure-before-restore")
        j.steps.append(evidence)
        raise
    finally:
        if not original:
            j.start()
            j.tap("打开侧栏")
            j.tap("设置")
            scroll_to_clickable(j, "阅读与浏览")
            set_switch(j, label, False)


AVC_BODY = "两段 AVC 测试画面。第一段是动态彩色图样，第二段是静态彩条。[开拍] #视频样本#"


def drawer_page(j, page):
    j.tap("打开侧栏")
    j.tap(page)


def compose_draft(j):
    body = "syntheticdraft01"
    other = "syntheticdraft02"
    drawer_page(j, "草稿箱")
    j.check("draft-empty", "草稿箱", "还没有草稿", "写微博")
    j.tap("写微博")
    j.check("compose", "写微博", "草稿箱", "取消", "发布")
    j.enter_text(body, input_label="分享新鲜事…")
    j.tap("草稿箱")
    j.check("editor-draft-box", "草稿箱", "写微博", "返回")
    j.tap("返回")
    j.wait_editable(text=body)
    j.check("editor-return-keeps-draft", "写微博", body, "发布")
    j.tap("草稿箱")
    j.tap("写微博")
    j.check("second-draft-empty", "写微博", "分享新鲜事…", "发布", absent=(body,))
    j.enter_text(other, input_label="分享新鲜事…")
    j.tap("草稿箱")
    j.check("other-draft-visible", "草稿箱", body)
    j.tap(body)
    j.wait_editable(text=body)
    j.check("draft-restored", "写微博", body, "发布", absent=(other,))
    j.tap("取消")
    j.wait("打开侧栏", absent=("发布", "取消"))
    drawer_page(j, "草稿箱")
    j.check("draft-saved", "草稿箱", body, other)
    j.tap(other)
    j.wait_editable(text=other)
    j.tap("取消")
    j.wait("打开侧栏", absent=("发布", "取消"))
    drawer_page(j, "草稿箱")
    j.check("both-drafts-persisted", "草稿箱", body, other)
    j.tap("清空")
    j.wait("清空全部草稿？")
    j.tap("清空")
    j.check("draft-deleted", "还没有草稿", "写微博", absent=(body, other))


def subfloor_history(j):
    comment = "第二段是彩条，分辨率和第一段不同。"
    search_fixture(j, "AVC", AVC_BODY)
    j.tap(AVC_BODY)
    j.wait("微博正文")
    tap_node(j, scroll_to(j, "查看全部 1 条回复"))
    j.check("subfloor", "评论回复", comment, "已复核。[开拍]")
    j.back()
    j.wait("微博正文", absent=("评论回复",))
    j.tap("更多")
    j.tap("编辑记录")
    j.check("edit-history", "编辑记录", "合成旧版本", "关闭")
    j.tap("关闭")
    j.check("edit-history-closed", "微博正文", absent=("编辑记录",))


IMAGE_COLLECTION = "content://media/external/images/media"
QUALITY_IMAGE_CASES = (
    (False, "quality-preview.jpg", (120, 240)),
    (True, "quality-original.jpg", (480, 960)),
)


def quality_image_filter(album, filename):
    if not re.fullmatch(r"[A-Za-z0-9_-]+", album):
        raise HarnessError("invalid synthetic album name")
    stem = filename.removesuffix(".jpg")
    digest = hashlib.sha256(f"127.0.0.1/media/{filename}".encode()).hexdigest()[:8]
    name = f"{stem}_{digest}.jpg"
    return name, shlex.quote(f"_display_name='{name}' AND relative_path='Pictures/{album}/'")


def quality_image_rows(j, user_id, where):
    output = j.adb.shell("content", "query", "--user", user_id, "--uri", IMAGE_COLLECTION,
                         "--projection", "_id:is_pending", "--where", where).strip()
    if output == "No result found.":
        return []
    rows = re.findall(r"Row: \d+ _id=(\d+), is_pending=([01])", output)
    if not rows or len(rows) != len(output.splitlines()):
        raise HarnessError("unexpected MediaStore query response")
    return rows


def cleanup_quality_images(j, user_id, album, filenames):
    for filename in filenames:
        name, where = quality_image_filter(album, filename)
        if quality_image_rows(j, user_id, where):
            j.adb.shell("content", "delete", "--user", user_id, "--uri", IMAGE_COLLECTION, "--where", where)
            if quality_image_rows(j, user_id, where):
                raise HarnessError(f"could not remove synthetic image: {name}")


def save_quality_image(j, user_id, album, filename, dimensions, save_label):
    from io import BytesIO
    from PIL import Image

    name, where = quality_image_filter(album, filename)
    if quality_image_rows(j, user_id, where):
        raise HarnessError("synthetic image already exists before save")
    j.steps.append({"checkpoint": "quality-absent-before-save", "album": album, "file": name})
    j.tap(save_label)
    deadline = time.monotonic() + 12
    while time.monotonic() < deadline:
        rows = quality_image_rows(j, user_id, where)
        if len(rows) > 1:
            raise HarnessError("multiple saved rows for one synthetic image")
        if len(rows) == 1 and rows[0][1] == "0":
            data = j.adb.read_bytes("exec-out", "content", "read", "--user", user_id,
                                    "--uri", f"{IMAGE_COLLECTION}/{rows[0][0]}")
            with Image.open(BytesIO(data)) as image:
                image.load()
                if image.format != "JPEG" or image.size != dimensions:
                    raise HarnessError("saved JPEG dimensions or format do not match selected quality")
            j.steps.append({"checkpoint": "saved-quality", "album": album, "file": name,
                            "dimensions": list(dimensions), "sha256": hashlib.sha256(data).hexdigest()})
            return
        time.sleep(.25)
    raise HarnessError("new synthetic image was not published after save")


def open_picture_album(j):
    tap_node(j, scroll_to(j, "图片保存相册"))
    j.wait("相册名称", "保存", "取消")
    return j.wait_editable().get("text", "")


def replace_picture_album(j, previous, value):
    tap_node(j, j.wait_editable(text=previous))
    j.wait_editable(focused=True, text=previous)
    j.adb.shell("input", "keyevent", "KEYCODE_MOVE_END")
    j.adb.shell("input", "keyevent", *(["KEYCODE_DEL"] * len(previous)))
    j.adb.shell("input", "text", value.replace(" ", "%s"))
    j.wait_editable(text=value)
    j.tap("保存")
    j.wait(f"Pictures/{value}", absent=("相册名称",))


def media_viewer(j):
    user_id = j.adb.shell("am", "get-current-user").strip()
    if not re.fullmatch(r"[0-9]+", user_id):
        raise HarnessError("could not identify the active Android user")
    label = "默认保存原图"
    drawer_page(j, "设置")
    scroll_to_clickable(j, "媒体与保存")
    original = scroll_to(j, label, description=True).get("checked") == "true"
    original_album = open_picture_album(j)
    if not re.fullmatch(r"[A-Za-z0-9_. -]+", original_album):
        j.tap("取消")
        raise HarnessError("original album name cannot be restored reliably by ADB text input")
    album = f"WeiboJourney-{uuid.uuid4().hex[:16]}"
    try:
        replace_picture_album(j, original_album, album)
        j.tap("返回")
        j.tap("返回")
        drawer_page(j, "设置")
        scroll_to_clickable(j, "媒体与保存")
        for save_original, filename, dimensions in QUALITY_IMAGE_CASES:
            set_switch(j, label, save_original)
            j.tap("返回")
            j.tap("返回")
            j.wait("全部关注 ▾")
            search_fixture(j, "qualityfixture", "存图画质验收 qualityfixture")
            j.tap("查看图片 1")
            save_label = "下载图片"
            j.check(f"viewer-{save_original}", "全屏图片", "关闭", "更多图片选项",
                    absent=(save_label, "保存图片", "保存原图", "原图", "标清"))
            j.tap("更多图片选项")
            j.check(f"viewer-menu-{save_original}", save_label, "系统分享",
                    absent=("下载原图", "保存原图", "复制图片链接"))
            save_quality_image(j, user_id, album, filename, dimensions, save_label)
            j.tap("关闭")
            j.wait("存图画质验收 qualityfixture")
            j.back()
            j.wait("全部关注 ▾")
            drawer_page(j, "设置")
            scroll_to_clickable(j, "媒体与保存")
    except HarnessError as error:
        evidence = {"checkpoint": "before-preference-restore", "error": str(error)}
        capture_failure(j, evidence, prefix="before-restore")
        j.steps.append(evidence)
        raise
    finally:
        try:
            j.start(isolated_loopback=True)
            drawer_page(j, "设置")
            scroll_to_clickable(j, "媒体与保存")
            set_switch(j, label, original)
            current_album = open_picture_album(j)
            if current_album != original_album:
                replace_picture_album(j, current_album, original_album)
            else:
                j.tap("取消")
        finally:
            cleanup_quality_images(j, user_id, album, (filename for _, filename, _ in QUALITY_IMAGE_CASES))
    j.tap("返回")
    j.tap("返回")
    search_fixture(j, "galleryfixture", "四图验收 galleryfixture")
    j.tap("查看图片 1")
    j.check("gallery-first", "1 / 4", "更多图片选项", "关闭", absent=("下载全部 4 张",))
    j.tap("更多图片选项")
    j.check("gallery-first-menu", "下载全部 4 张", "下载图片", "系统分享", absent=("复制图片链接",))
    j.back()
    j.wait("1 / 4", absent=("下载全部 4 张",))
    width, height = png_dimensions(screenshot(j.adb))
    j.adb.shell("input", "swipe", str(int(width * .8)), str(height // 2), str(int(width * .2)), str(height // 2), "450")
    j.check("gallery-second", "2 / 4", "更多图片选项")
    j.tap("更多图片选项")
    j.check("gallery-second-menu", "下载全部 4 张", "下载图片", "系统分享", absent=("复制图片链接",))
    j.back()
    j.wait("2 / 4", absent=("下载全部 4 张",))
    j.tap("关闭")
    j.check("gallery-return", "四图验收 galleryfixture")


def assert_selected_clip(xml, expected, other):
    target, selected = selected_action(xml, expected)
    alternative, also_selected = selected_action(xml, other)
    if target.get("bounds") == alternative.get("bounds") or not selected or also_selected:
        raise HarnessError("video clip selection is not exclusive")


def tap_video_control(j, label):
    xml = active_ui(j.adb)
    if not matching_nodes(xml, label):
        targets = [node for _, node in app_nodes(xml)
                   if node.get("clickable") == "true" and node.get("enabled") == "true"]
        # With controls hidden the player exports only its unlabeled gesture surface.
        if len(targets) == 1 and not (targets[0].get("text") or targets[0].get("content-desc")):
            j.require_fixture_foreground()
            tap_node(j, targets[0])
        xml = j.wait(label)
    x, y = clickable_point(xml, label)
    j.adb.shell("input", "tap", str(x), str(y))


def video_audio_fallback(j):
    # The 1080p fixture is silent. A nominal 480p alias actually carries 270p with AAC.
    search_fixture(j, "speedmutefixture", "倍速与静音恢复验收 speedmutefixture")
    j.tap("播放视频")
    # Use one UI snapshot before the running player's controls auto-hide.
    x, y = clickable_point(j.wait("播放进度", "暂停"), "暂停")
    j.adb.shell("input", "tap", str(x), str(y))
    # A slow dump can outlast auto-hide. The first tap then only reveals
    # controls. Pause only if the player still explicitly offers that action.
    current = active_ui(j.adb)
    if matching_nodes(current, "暂停"):
        x, y = clickable_point(current, "暂停")
        j.adb.shell("input", "tap", str(x), str(y))
    j.wait("播放进度", "播放", absent=("暂停",))
    j.tap("更多视频选项")
    j.check("video-audio-fallback", "清晰度", "480P", "1.25×")
    j.tap("清晰度")
    j.check("video-audio-sources", "1080P", "480P", "720P", "270P", absent=("1.25×",))
    for quality in ("270P", "480P", "1080P", "720P"):
        j.tap(quality)
        j.check("video-" + quality, "清晰度", quality, "1.25×")
        j.tap("清晰度")
        xml = j.wait("270P", "480P", "720P", absent=("1.25×",))
        if not selected_action(xml, quality)[1]:
            raise HarnessError("quality was not selected")
    j.tap("返回播放设置")
    j.wait("1.25×", "720P")
    j.tap("1.25×")
    j.check("speed-panel-quarter", "1.25×", "720P")
    j.tap("1.5×")
    j.check("speed-panel-half", "1.5×", "720P")
    j.back()
    j.wait("倍速 1.5×", "播放")
    for orientation in ("portrait", "landscape"):
        if orientation == "landscape":
            j.tap("切换全屏")
            dismiss_immersive_prompt(j)
            j.wait("退出全屏")
            j.tap("更多视频选项")
            settings = j.check("landscape-settings", "播放设置", "清晰度", "关闭菜单")
            screen_width, _ = png_dimensions(screenshot(j.adb))
            if tap_point(settings, "关闭菜单")[0] < screen_width * .85:
                raise HarnessError("landscape settings did not dock on the right")
            j.tap("清晰度")
            j.check("landscape-quality", "1080P", "720P", "480P", "270P", "返回播放设置")
            j.back()
            j.wait("播放设置", "清晰度")
            j.tap("关闭菜单")
            j.wait("退出全屏", "倍速 1.5×", absent=("关闭菜单",))
        width, height = png_dimensions(screenshot(j.adb))
        if (width > height) != (orientation == "landscape"):
            raise HarnessError("player orientation did not change")
        point = str(width // 2), str(height // 2)
        j.adb.shell("input", "motionevent", "DOWN", *point)
        try:
            xml = j.check("boost-" + orientation, "倍速 2×", absent=("2.0× 倍速快进中",))
            _, y = tap_point(xml, "倍速 2×")
            if y < height * .75:
                raise HarnessError("speed boost obscures the video")
        finally:
            j.adb.shell("input", "motionevent", "UP", *point)
        j.check("restore-" + orientation, "倍速 1.5×", absent=("倍速 2×",))
    j.back()
    j.check("fullscreen-system-back", "切换全屏", "倍速 1.5×", "播放", absent=("退出全屏",))
    j.tap("切换全屏")
    j.wait("退出全屏")
    j.tap("返回")
    portrait = j.check("fullscreen-arrow-back", "切换全屏", "播放进度", absent=("退出全屏",))
    x, y = tap_point(portrait, "播放进度")
    j.adb.shell("input", "tap", str(x), str(y))
    j.check("resume-midpoint", "播放进度", "播放")
    j.tap("返回")
    j.wait("播放视频")
    j.tap("播放视频")
    tap_video_control(j, "暂停")
    resumed = j.check("resume-reopened", "播放进度", "播放", absent=("暂停",))
    # The 45-second fixture was paused at its midpoint before reopening.
    if not any(re.fullmatch(r"−0:(?:0[1-9]|1[0-9]|2[0-5])", node.get("text", "")) for _, node in app_nodes(resumed)):
        raise HarnessError("reopened video did not resume near midpoint")


def video_player(j):
    search_fixture(j, "AVC", AVC_BODY)
    j.tap("播放视频 1/2")
    # The first UI dump can outlast this five-second clip on a busy emulator.
    # Replay from the transport button and still require a real pause.
    xml = j.wait("1 / 2", "播放进度")
    if matching_nodes(xml, "播放下一段") and matching_nodes(xml, "播放"):
        x, y = clickable_point(xml, "播放")
        j.adb.shell("input", "tap", str(x), str(y))
        xml = j.wait("暂停", absent=("播放下一段",))
    if matching_nodes(xml, "暂停"):
        x, y = clickable_point(xml, "暂停")
        j.adb.shell("input", "tap", str(x), str(y))
    else:
        tap_video_control(j, "暂停")
    social = (AVC_BODY, "离线影像笔记", "关注", "评论", "转发", "点赞", "收藏", "分享")
    paused = j.check("video-paused", "1 / 2", "选段", "下一段", "播放进度", "播放",
                     absent=(*social, "播放下一段", "暂停"))
    # The second clip can finish before a full UI dump. Its transport button
    # stays in the same slot, so pause there and verify the selected clip and time.
    px, py = clickable_point(paused, "播放")
    sx, sy = clickable_point(paused, "下一段")
    j.adb.shell("input", "tap", str(px), str(py))
    j.adb.shell("input", "tap", str(sx), str(sy))
    time.sleep(.35)
    j.adb.shell("input", "tap", str(px), str(py))
    j.check("video-second", "2 / 2", "上一段", "播放进度", "播放", absent=("暂停", "−0:00"))
    j.tap("选段")
    assert_selected_clip(j.check("clip-list", "视频 1", "视频 2"), "视频 2", "视频 1")
    j.back()
    j.wait("播放进度", absent=("关闭菜单",))
    for label in ("1×", "1.25×", "1.5×", "2×", "1×", "1.25×"):
        j.tap("倍速 " + label)
    j.check("video-speed", "倍速 1.5×")
    j.tap("静音播放")
    j.check("video-muted", "已静音，点按取消静音")
    j.tap("已静音，点按取消静音")
    j.tap("切换全屏")
    dismiss_immersive_prompt(j)
    j.check("video-fullscreen", "退出全屏", "播放进度", absent=social)
    x, y = clickable_point(j.wait("退出全屏"), "退出全屏")
    j.adb.shell("input", "tap", str(x), str(y))
    j.check("video-fullscreen-exited", "切换全屏", "2 / 2", "播放进度", "倍速 1.5×", "静音播放", "播放",
                     absent=("退出全屏",))
    j.tap("选段")
    assert_selected_clip(j.wait("视频 1", "视频 2"), "视频 2", "视频 1")
    j.back()
    j.wait("播放进度", absent=("关闭菜单",))
    j.tap("返回")
    j.check("video-return", AVC_BODY, absent=("播放进度",))


def refresh_messages(j):
    j.require_fixture_foreground()
    width, height = png_dimensions(screenshot(j.adb))
    x = str(width // 2)
    j.adb.shell("input", "swipe", x, str(height * 3 // 10), x, str(height * 8 // 10), "500")
    j.require_fixture_foreground()


def dm_chat(j):
    peer = "推广样本"
    body = "syntheticdm01"
    j.tap("消息")
    j.check("dm-before-read", "私信", peer, f"{peer} 未读 1 条", "未读消息 7 条", "一键已读（本机）",
            absent=("打开微博网页版私信",))
    j.tap(peer)
    j.check("dm-chat", peer, "合成会话消息", "写私信…")
    j.tap("返回")
    j.check("dm-read-back", "私信", peer, "未读消息 6 条", absent=(f"{peer} 未读 1 条", "打开微博网页版私信"))
    refresh_messages(j)
    j.check("dm-read-refresh", "私信", peer, "未读消息 6 条", absent=(f"{peer} 未读 1 条",))
    j.tap(peer)
    j.check("dm-read-reopen", peer, "合成会话消息", "写私信…")
    j.tap("私信内容")
    j.check("dm-keyboard", peer, "合成会话消息", "发送")
    j.enter_text(body)
    j.tap("发送")
    j.check("dm-sent", peer, body, "写私信…")
    j.tap("返回")
    j.wait("私信", peer)
    j.tap(peer)
    j.check("dm-reopened", peer, body)
    j.tap("返回")
    j.check("dm-before-bulk", "私信", peer, "未读消息 6 条", "一键已读（本机）",
            absent=(f"{peer} 未读 1 条",))
    j.tap("一键已读（本机）")
    xml = j.check("dm-bulk-read", "私信", peer, "一键已读（本机）",
                  absent=(f"{peer} 未读 1 条", "@我的 1", "评论 2", "赞 3"))
    assert_no_unread_total(xml)


def matches_dm_write_fault(log, pid, accepted):
    ready = False
    events = []
    for line in log.splitlines():
        marker = DM_READY.fullmatch(line)
        if marker and int(marker[1]) == pid:
            if ready:
                return False
            ready = True
            continue
        event = re.fullmatch(r"D/WeiboFixture\(\s*(\d+)\): (dm_write|dm_read)=(accepted|rejected)", line)
        if ready and event and int(event[1]) == pid:
            events.append((event[2], event[3]))
    expected = [("dm_write", "accepted"), ("dm_read", "rejected")] if accepted else [("dm_write", "rejected")]
    return ready and events == expected


def dm_write_fault(j, accepted):
    peer, control = "推广样本", "离线编辑部"
    body = "syntheticdmaccepted" if accepted else "syntheticdmrejected"
    j.tap("消息")
    j.check("dm-fault-peers", "私信", peer, control)
    j.tap(control)
    j.check("dm-fault-control-before", control, "合成会话消息", absent=(body,))
    j.tap("返回")
    j.tap(peer)
    j.check("dm-fault-target-before", peer, "合成会话消息", "写私信…", absent=(body,))
    j.tap("私信内容")
    j.enter_text(body)
    j.tap("发送")
    if accepted:
        j.check("dm-fault-read-rejected", peer, "暂时无法加载私信记录", "重试", "写私信…",
                "私信已发送，但暂时无法刷新会话；请勿重复发送", absent=(body,))
        j.tap("重试")
        xml = j.check("dm-fault-read-recovered", peer, body, "写私信…", absent=("暂时无法加载私信记录",))
        if len(matching_nodes(xml, body)) != 1:
            raise HarnessError("recovered conversation must contain exactly one accepted message")
    else:
        xml = j.check("dm-fault-send-rejected", peer, "私信发送失败，请重试", "合成会话消息", body)
        if len(editable_nodes(xml, text=body)) != 1 or len(matching_nodes(xml, body)) != 1:
            raise HarnessError("rejected message must remain only in the original editable field")
    j.tap("返回")
    j.tap(peer)
    expected = (peer, body, "写私信…") if accepted else (peer, "合成会话消息", body)
    xml = j.check("dm-fault-target-reopened", *expected)
    if len(matching_nodes(xml, body)) != 1:
        raise HarnessError("message duplicated or missing on reopen")
    if not accepted and len(editable_nodes(xml, text=body)) != 1:
        raise HarnessError("rejected draft must remain only in the editable field on reopen")
    j.tap("返回")
    j.tap(control)
    j.check("dm-fault-control-after", control, "合成会话消息", absent=(body,))
    j.require_fixture_foreground()
    log = j.adb.text("logcat", "-d", "-v", "brief", "-T", j.launch_since,
                     f"--pid={j.fixture_pid}", "WeiboFixture:D", "*:S")
    if not matches_dm_write_fault(log, j.fixture_pid, accepted):
        raise HarnessError("unexpected same-process synthetic DM write/read event sequence")


def dm_send_rejected(j):
    dm_write_fault(j, accepted=False)


def dm_sent_read_rejected(j):
    dm_write_fault(j, accepted=True)


def dm_read_versions(j):
    a, b = "推广样本", "离线编辑部"
    a_badge, b_badge = f"{a} 未读 1 条", f"{b} 未读 1 条"
    initial = ("私信", a, b, a_badge, b_badge, "未读消息 8 条")
    j.tap("消息")
    j.check("dm-two-unread", *initial)
    j.tap(a)
    j.check("dm-history-rejected", "暂时无法加载私信记录", "重试")
    j.tap("返回")
    j.check("dm-failure-keeps-badges", *initial)
    j.tap(a)
    j.check("dm-a1-open", a, "合成会话消息")
    j.tap("返回")
    j.check("dm-a1-read", "私信", a, b_badge, "未读消息 7 条", absent=(a_badge,))
    j.start(isolated_loopback=True, dm_read_stage="initial")
    j.tap("消息")
    j.check("dm-a1-restart", "私信", a, b_badge, "未读消息 7 条", absent=(a_badge,))
    j.start(isolated_loopback=True, dm_read_stage="replacement")
    j.tap("消息")
    j.check("dm-a2-same-count", *initial, "合成新会话消息")
    j.tap(a)
    j.check("dm-a2-open", a, "合成新会话消息")
    j.tap("返回")
    j.check("dm-a2-read", "私信", a, b_badge, "未读消息 7 条", absent=(a_badge,))
    refresh_messages(j)
    j.check("dm-a2-refresh", "私信", a, b_badge, "未读消息 7 条", absent=(a_badge,))
    j.tap("一键已读（本机）")
    xml = j.check("dm-a2-bulk-read", "私信", a, b, absent=(a_badge, b_badge, "@我的 1", "评论 2", "赞 3"))
    assert_no_unread_total(xml)
    j.message_read_id = uuid.uuid4().hex
    j.start(isolated_loopback=True, dm_read_stage="empty")
    j.tap("消息")
    j.check("dm-empty-before", *initial)
    j.tap(a)
    j.check("dm-empty-history", a, "合成会话消息", "未返回更多历史记录",
            absent=("最新消息摘要", "复制摘要", "网页版查看", "暂无聊天记录", "暂时无法加载私信记录"))
    j.tap("返回")
    j.check("dm-empty-summary-read", "私信", a, b, b_badge, "未读消息 7 条",
            absent=(a_badge, "未读消息 8 条"))


DM_404_PAYLOAD = "message_read stage=Http status=404"
DM_READY = re.compile(r"D/WeiboFixture\(\s*(\d+)\): fixture_ready")
DM_READ = re.compile(r"D/WeiboRead\(\s*(\d+)\): (.*)")


def matches_dm_404_diagnostic(log, pid):
    ready = False
    messages = []
    for raw in log.splitlines():
        marker = DM_READY.fullmatch(raw)
        if marker and int(marker[1]) == pid:
            ready = True
            messages.clear()
            continue
        event = DM_READ.fullmatch(raw)
        if ready and event and int(event[1]) == pid:
            messages.append(event[2])
    return ready and messages == [DM_404_PAYLOAD]


def installed_apk_identity(adb, apk):
    try:
        with apk.open("rb") as stream:
            expected = hashlib.file_digest(stream, "sha256").hexdigest()
    except OSError:
        raise HarnessError("current reference APK is unavailable") from None
    try:
        user_id = adb.shell("am", "get-current-user").strip()
    except HarnessError:
        user_id = ""
    user_args = ("--user", user_id) if re.fullmatch(r"[0-9]+", user_id) else ()
    paths = adb.shell("pm", "path", *user_args, PACKAGE).splitlines()
    bases = [p.removeprefix("package:") for p in paths if p.startswith("package:") and p.endswith("/base.apk")]
    if len(bases) != 1 or not re.fullmatch(r"/data/app/[A-Za-z0-9_./~+=-]+/base\.apk", bases[0]):
        raise HarnessError("cannot identify installed base APK")
    actual = adb.shell("sha256sum", bases[0]).split()
    if not actual or actual[0] != expected:
        raise HarnessError("installed APK does not match reference APK")
    return expected


def dm_404(j):
    j.wait("全部关注 ▾", "消息", absent=("信息流选择面板", "关闭侧栏"))
    j.require_fixture_foreground()
    j.tap("消息")
    xml = j.wait("私信")
    unavailable = "暂时无法读取私信列表，可在网页版查看。"
    if not matching_nodes(xml, unavailable):
        j.require_fixture_foreground()
        j.tap("私信")
    xml = j.check("dm-404-user-facing", unavailable, "私信", "打开微博网页版私信",
                  absent=("查看官方私信帮助", "暂时没有私信会话", "重试", "推广样本"))
    labels = (unavailable, "打开微博网页版私信")
    bounds = []
    for label in labels:
        nodes = matching_nodes(xml, label)
        if len(nodes) != 1:
            raise HarnessError("expected one node per DM error action")
        bounds.append(node_bounds(nodes[0]))
    centers = [(b[0] + b[2]) / 2 for b in bounds]
    tolerance = max(2, png_dimensions(screenshot(j.adb))[0] * .01)
    if max(centers) - min(centers) > tolerance or any(a[3] > b[1] for a, b in zip(bounds, bounds[1:])):
        raise HarnessError("DM error and recovery controls are not vertically grouped and aligned")
    j.steps.append({"checkpoint": "dm-404-recovery-geometry", "bounds": bounds, "tolerance_px": tolerance})
    text = " ".join(n.get("text", "") + " " + n.get("content-desc", "") for _, n in app_nodes(xml))
    if re.search(r"HTTP|404|Exception|stacktrace", text, re.I):
        raise HarnessError("diagnostic exposed in user UI")
    j.require_fixture_foreground()
    logs = j.adb.text("logcat", "-d", "-v", "brief", "-T", j.launch_since,
                      f"--pid={j.fixture_pid}", "WeiboFixture:D", "WeiboRead:D", "*:S")
    j.require_fixture_foreground()
    if not matches_dm_404_diagnostic(logs, j.fixture_pid):
        raise HarnessError("missing or unexpected redacted diagnostic")
    write_json(j.directory / "diagnostic.json", {"stage": "Http", "status": 404, "matched_count": 1,
                                                "all_messages_exact_allowlisted": True})


def secondary_pages(j):
    body = "竖图验收 portraitfixture"
    search_fixture(j, "portraitfixture", body)
    j.tap(body)
    j.wait("微博正文", body)
    j.tap("更多")
    j.tap("收藏")
    j.wait("微博正文", body, "返回", absent=("复制正文", "选择文字"))
    j.tap("返回")
    j.wait("搜索用户和微博", body, "返回", absent=("微博正文",))
    j.tap("返回")
    j.wait("全部关注 ▾")
    drawer_page(j, "收藏/赞/评论")
    j.check("favorites", "收藏/赞/评论", "收藏", "赞过", "评论", body)
    j.tap("返回")
    j.wait("全部关注 ▾")
    drawer_page(j, "浏览历史")
    j.check("history", "浏览历史", body)
    j.tap("返回")
    j.wait("全部关注 ▾")
    drawer_page(j, "个人资料")
    j.tap("关注")
    j.check("following", "关注列表")
    j.tap("返回")
    j.wait("我的", "关注", "粉丝")
    j.tap("粉丝")
    j.check("followers", "粉丝列表")
    j.tap("返回")
    j.wait("我的", "关注", "粉丝")
    j.tap("返回")
    j.wait("全部关注 ▾")
    for section, expected in (
        ("本机屏蔽规则", "关键词"),
        ("账号管理", "添加账号"),
        ("关于与帮助", "VeBo"),
    ):
        drawer_page(j, "设置")
        if section == "本机屏蔽规则":
            scroll_to_clickable(j, "屏蔽设置")
        scroll_to_clickable(j, "屏蔽规则" if section == "本机屏蔽规则" else section)
        j.check(section, section, expected)
        if section == "本机屏蔽规则":
            j.check("local-rule-title", section, expected, absent=("本地屏蔽规则",))
        if section == "关于与帮助":
            build_file = Path(__file__).resolve().parents[1] / "app/build.gradle.kts"
            version = re.search(r'val appVersion = "([0-9.]+)"', build_file.read_text(encoding="utf-8")).group(1)
            j.check("about-version-help", f"版本 {version}", "阅读帮助",
                    "点首页分组标题可切换或管理分组。单击「微博」回最新，双击刷新。",
                    absent=("调试工具", "本地测试与诊断", f"版本 {version} ·"))
        j.tap("返回")
        if section == "本机屏蔽规则":
            j.wait("屏蔽设置", "返回")
            j.tap("返回")
        j.wait("设置", "返回")
        j.tap("返回")
        j.wait("全部关注 ▾")
    j.check("secondary-return", "全部关注 ▾")


def local_management(j):
    first, second = "竖图验收 portraitfixture", "动图验收 giffixture"
    for query, body in (("portraitfixture", first), ("giffixture", second)):
        search_fixture(j, query, body)
        j.tap(body)
        j.wait("微博正文", body)
        j.tap("返回")
        j.wait("搜索用户和微博", body, absent=("微博正文",))
        j.tap("返回")
        j.wait("全部关注 ▾")
    drawer_page(j, "浏览历史")
    j.check("history-two", "浏览历史", first, second, "清空")
    j.tap("清空")
    j.check("history-clear-before-cancel", "清空浏览历史？", "将删除本机全部浏览记录，不影响微博。", "取消", "清空")
    j.tap("取消")
    j.check("history-clear-cancelled", first, second)

    def remove_top(checkpoint):
        xml = j.wait(first, second, "移除此条浏览记录")
        nodes = matching_nodes(xml, "移除此条浏览记录")
        bodies = [matching_nodes(xml, body) for body in (second, first)]
        if len(nodes) != 2 or any(len(matches) != 1 for matches in bodies):
            raise HarnessError("expected two distinct history entries and removal actions")
        targets = sorted(nodes, key=lambda node: node_bounds(node)[1])
        if node_bounds(bodies[0][0])[1] >= node_bounds(bodies[1][0])[1]:
            raise HarnessError("unexpected history order")
        tap_node(j, targets[0])
        j.check(checkpoint, "删除这条浏览记录？", "仅移除本机浏览记录，不影响微博。", "取消", "删除")

    remove_top("history-single-before-cancel")
    j.tap("取消")
    j.check("history-single-cancelled", first, second)
    remove_top("history-single-before-delete")
    j.tap("删除")
    j.check("history-one-remaining", "浏览历史", first, absent=(second, "删除这条浏览记录？"))
    j.tap("清空")
    j.check("history-clear-before-delete", "清空浏览历史？", "将删除本机全部浏览记录，不影响微博。", "取消", "清空")
    j.tap("清空")
    j.check("history-empty", "浏览历史", "暂无浏览历史",
            absent=(first, second, "清空", "移除此条浏览记录"))
    j.tap("返回")
    j.wait("全部关注 ▾")
    account_entry(j)


def account_entry(j):
    j.require_fixture_foreground()
    drawer_page(j, "设置")
    scroll_to_clickable(j, "账号管理")
    xml = j.check("account-empty-action", "账号管理", "还没有账号", "添加账号")
    x, y = clickable_point(xml, "添加账号")
    explanation = matching_nodes(xml, "还没有账号")
    if len(explanation) != 1 or y <= node_bounds(explanation[0])[3]:
        raise HarnessError("empty account action is not below the explanation")
    j.require_fixture_foreground()
    j.adb.shell("input", "tap", str(x), str(y))
    empty = ("账号管理", "添加账号", "还没有账号")
    shell = ("微博官方页面", "登录入口 · passport.weibo.com", "无法打开微博登录页，请检查网络后重试。", "关闭微博登录")
    xml = j.check("account-login-entry", "添加账号", *shell, "重试", absent=(empty[2],))
    clickable_point(xml, "重试")
    x, y = clickable_point(xml, "关闭微博登录")
    j.adb.shell("input", "tap", str(x), str(y))
    xml = j.check("account-close-return", *empty, absent=shell)
    x, y = clickable_point(xml, "添加账号")
    j.adb.shell("input", "tap", str(x), str(y))
    j.wait(*shell)
    j.back()
    xml = j.check("account-empty-return", *empty, absent=shell)
    clickable_target(xml, "添加账号")
    j.require_fixture_foreground()
    write_json(j.directory / "account-entry-provenance.json", {"fixture_ready_pid": j.fixture_pid,
                                                                  "same_pid_on_return": True})



def saved_posts(j):
    j.require_fixture_foreground()
    sent_text = "sidebar" + uuid.uuid4().hex[:8]
    favorite_body = "竖图验收 portraitfixture"
    like_body = "动图验收 giffixture"
    search_fixture(j, "portraitfixture", favorite_body)
    j.tap(favorite_body)
    j.wait("微博正文", favorite_body)
    j.tap("更多")
    j.tap("收藏")
    j.wait("微博正文", favorite_body, absent=("选择文字",))
    j.tap("写评论…")
    j.wait("评论内容", "发送")
    j.adb.shell("input", "text", sent_text)
    j.wait(sent_text)
    j.tap("发送")
    j.wait("微博正文", "写评论…", absent=("评论内容",))
    j.tap("返回")
    j.wait("搜索用户和微博", favorite_body, absent=("微博正文",))
    j.tap("返回")
    j.wait("全部关注 ▾")
    search_fixture(j, "giffixture", like_body)
    xml = j.check("saved-like-before", "搜索用户和微博", like_body, "点赞")
    target, selected = selected_action(xml, "点赞")
    if not selected:
        x, y = clickable_point(xml, "点赞")
        if target.get("long-clickable") == "true":
            j.adb.shell("input", "swipe", str(x), str(y), str(x), str(y), "800")
        else:
            j.adb.shell("input", "tap", str(x), str(y))
    deadline = time.monotonic() + 12
    while time.monotonic() < deadline:
        xml = j.wait("搜索用户和微博", like_body, "点赞")
        _, selected = selected_action(xml, "点赞")
        if selected:
            break
        time.sleep(.25)
    else:
        raise HarnessError("like action did not change the post's selected state")
    j.check("saved-like-selected", "搜索用户和微博", like_body, "点赞")
    j.tap("返回")
    j.wait("全部关注 ▾")
    drawer_page(j, "收藏/赞/评论")
    j.check("saved-favorites", "收藏/赞/评论", "收藏", "赞过", "评论", favorite_body, absent=(like_body, sent_text))
    j.tap(favorite_body)
    j.check("favorite-detail", "微博正文", favorite_body)
    j.tap("返回")
    j.wait("收藏/赞/评论", favorite_body, absent=("微博正文",))
    j.tap("赞过", text_only=True)
    j.check("saved-likes", "收藏/赞/评论", "搜索已加载的点赞", like_body, absent=(favorite_body, sent_text))
    j.tap(like_body)
    j.check("liked-detail", "微博正文", like_body)
    j.tap("返回")
    j.check("saved-like-return", "收藏/赞/评论", like_body, absent=(favorite_body, "微博正文"))
    j.tap("评论", text_only=True)
    j.check("sent-comments", "仅包含本机发出的评论", "搜索评论", sent_text,
            "查看原微博", favorite_body, absent=(like_body, "搜索已加载的收藏", "搜索已加载的点赞"))
    j.enter_text(sent_text[4:], description="搜索评论")
    j.wait(sent_text[4:], sent_text)
    j.back()
    j.tap(sent_text)
    j.check("sent-comment-original", "微博正文", favorite_body, absent=(like_body,))
    j.tap("返回")
    j.check("sent-comment-return", "收藏/赞/评论", sent_text[4:], sent_text, absent=("微博正文",))
    j.tap("收藏", text_only=True)
    j.check("saved-favorite-tab-return", "搜索已加载的收藏", favorite_body, absent=(like_body, sent_text))
    j.tap(favorite_body)
    j.wait("微博正文", favorite_body)
    j.tap("更多")
    j.tap("取消收藏")
    j.wait("操作未完成，请重试")
    j.tap("返回")
    j.check("saved-rejected-unfavorite", "收藏/赞/评论", favorite_body, absent=("微博正文",))
    j.tap(favorite_body)
    j.wait("微博正文", favorite_body)
    j.tap("更多")
    j.tap("取消收藏")
    j.wait("微博正文", favorite_body, absent=("取消收藏",))
    j.tap("返回")
    j.check("saved-confirmed-unfavorite", "收藏/赞/评论", absent=(favorite_body, "微博正文"))
    j.tap("评论", text_only=True)
    j.check("saved-comment-query-retained", "搜索评论", sent_text[4:], sent_text)


def like_state(xml):
    target, selected = selected_action(xml, "点赞")
    counts = [int(node.get("text")) for node in target.iter("node") if node.get("text", "").isdigit()]
    if len(counts) > 1:
        raise HarnessError("ambiguous like count")
    return selected, counts[0] if counts else 0


def matches_single_like_action(log, pid):
    ready = False
    actions = []
    for line in log.splitlines():
        marker = DM_READY.fullmatch(line)
        if marker and int(marker[1]) == pid:
            if ready:
                return False
            ready = True
            continue
        event = re.fullmatch(r"D/WeiboFixture\(\s*(\d+)\): interaction=(like_set|like_cancel) response=(true|false)", line)
        if ready and event and int(event[1]) == pid:
            actions.append((event[2], event[3]))
    return ready and actions == [("like_set", "true")]


def like_rejected(j):
    body = "动图验收 giffixture"
    feedback = "操作未完成，请重试"
    search_fixture(j, "giffixture", body)
    xml = j.check("like-rejection-before", "搜索用户和微博", body, "点赞", absent=(feedback,))
    original = like_state(xml)
    if original != (False, 0):
        raise HarnessError("isolated like fixture must start unliked with zero count")
    target, _ = selected_action(xml, "点赞")
    x, y = clickable_point(xml, "点赞")
    j.require_fixture_foreground()
    if target.get("long-clickable") == "true":
        j.adb.shell("input", "swipe", str(x), str(y), str(x), str(y), "800")
    else:
        j.adb.shell("input", "tap", str(x), str(y))
    xml = j.check("like-rejection-feedback", "搜索用户和微博", body, "点赞", feedback)
    if like_state(xml) != original:
        raise HarnessError("rejected like did not restore heart and count")
    j.tap(body)
    xml = j.check("like-rejection-detail", "微博正文", body, "点赞")
    if like_state(xml) != original:
        raise HarnessError("detail did not preserve rejected like state")
    j.tap("返回")
    xml = j.check("like-rejection-list-return", "搜索用户和微博", body, "点赞", absent=("微博正文",))
    if like_state(xml) != original:
        raise HarnessError("return to search did not preserve rejected like state")
    j.tap("返回")
    j.wait("全部关注 ▾")
    drawer_page(j, "收藏/赞/评论")
    j.wait("收藏/赞/评论", "赞过")
    j.tap("赞过")
    j.check("like-rejection-own-likes", "收藏/赞/评论", "赞过", "还没有赞过的微博。", absent=(body,))
    j.require_fixture_foreground()
    log = j.adb.text("logcat", "-d", "-v", "brief", "-T", j.launch_since,
                     f"--pid={j.fixture_pid}", "WeiboFixture:D", "*:S")
    j.require_fixture_foreground()
    if not matches_single_like_action(log, j.fixture_pid):
        raise HarnessError("expected exactly one like action from this isolated process")
    write_json(j.directory / "like-action.json", {"action": "like_set", "count": 1,
                                                 "initial": list(original), "rolled_back": True})


def live_page_geometry(xml, page):
    nodes = [matching_nodes(xml, label) for label in ("关闭", f"{page} / 3")]
    if (any(len(matches) != 1 for matches in nodes)
            or matching_nodes(xml, "LIVE 重试")
            or len(matching_nodes(xml, "LIVE")) != (0 if page == 2 else 1)):
        raise HarnessError(f"expected stable Live viewer page {page} / 3")
    images = matching_nodes(xml, "全屏图片")
    root = ElementTree.fromstring(xml)
    parents = {child: parent for parent in root.iter() for child in parent}
    players = [node for node in root.iter("node") if node.get("package") == PACKAGE
               and node.get("class") == "androidx.compose.ui.viewinterop.ViewFactoryHolder"]
    if len(images) == 1 and not players:
        viewport = node_bounds(images[0])
    elif page != 2 and not images and len(players) == 1:
        player = players[0]
        parent = parents.get(player)
        if parent is None or parent.get("package") != PACKAGE or parent.get("class") != "android.view.View":
            raise HarnessError("Live player has no matching image viewport")
        viewport = node_bounds(parent)
        bounds = node_bounds(player)
        children = [child for child in player if child.get("package") == PACKAGE
                    and child.get("class") == "android.view.View" and node_bounds(child) == bounds]
        expected = live_media_rect(viewport, (viewport[2], viewport[3]))
        if len(children) != 1 or any(abs(a - b) > 2 for a, b in zip(bounds, expected)):
            raise HarnessError("Live player does not fit the expected media viewport")
    else:
        raise HarnessError("expected exactly one appropriate Live media node")
    return tuple(node_bounds(matches[0]) for matches in nodes) + (viewport,)


def live_media_rect(viewport, screen_size):
    # Full-screen image semantics describe the fit viewport, not the bitmap.
    left, top, right, bottom = viewport
    if not (0 <= left < right <= screen_size[0] and 0 <= top < bottom <= screen_size[1]):
        raise HarnessError("invalid Live media viewport")
    width = min(right - left, round((bottom - top) * 16 / 9))
    height = round(width * 9 / 16)
    x = (left + right - width) // 2
    y = (top + bottom - height) // 2
    return x, y, x + width, y + height


def live_frame_color(png, rect):
    """Identify a full spatial pattern, never a dominant screen color."""
    from io import BytesIO
    from PIL import Image, ImageChops, ImageStat
    from live_fixture_media import GRID, BACKGROUNDS, STAGES, pattern

    with Image.open(BytesIO(png)) as image:
        width, height = image.size
        # Compose image and Surface rounding can differ by a physical pixel.
        # Measure only within two pixels of the predicted fitted rectangle.
        left, top, right, bottom = rect
        window = (max(0, left - 2), max(0, top - 2), min(width, right + 2), min(height, bottom + 2))
        rgb = image.crop(window).convert("RGB")
        peak = ImageChops.lighter(ImageChops.lighter(rgb.getchannel("R"), rgb.getchannel("G")), rgb.getchannel("B"))
        visible = peak.point(lambda value: 255 if value > 20 else 0).getbbox()
        if visible is None:
            return "unknown"
        actual = (window[0] + visible[0], window[1] + visible[1],
                  window[0] + visible[2], window[1] + visible[3])
        if any(abs(a - b) > 2 for a, b in zip(actual, rect)):
            return "unknown"
        left, top, right, bottom = actual
        # Fit letterboxing must remain black immediately outside the same media rectangle.
        guards = [(left, top - 4, right, top), (left, bottom, right, bottom + 4),
                  (left - 4, top, left, bottom), (right, top, right + 4, bottom)]
        for x1, y1, x2, y2 in guards:
            if 0 <= x1 < x2 <= width and 0 <= y1 < y2 <= height:
                if max(ImageStat.Stat(image.crop((x1, y1, x2, y2)).convert("RGB")).mean) > 20:
                    return "unknown"
        sampled = image.crop(actual).convert("RGB").resize(GRID, Image.Resampling.BOX)
    matches = []
    for asset in BACKGROUNDS:
        for stage in STAGES if asset in ("first", "second") else (None,):
            difference = ImageChops.difference(sampled, pattern(asset, stage))
            if max(channel[1] for channel in difference.getextrema()) <= 30:
                matches.append(f"{asset}-{stage}" if stage else asset)
    return matches[0] if len(matches) == 1 else "unknown"


def sample_live_motion(j, phase, page, xml, timeout=32):
    from live_fixture_media import STAGES, STAGE_SECONDS

    geometry = live_page_geometry(xml, page)
    asset = {1: "first", 2: "static", 3: "second"}[page]
    expected = [f"{asset}-{stage}" for stage in STAGES]
    cover = f"{asset}-cover"
    start = time.monotonic()
    samples = []
    report = {"checkpoint": phase, "page": page, "samples": samples}
    j.steps.append(report)
    size = rect = None
    progress = consecutive_cover = 0
    static_since = None
    while (now := time.monotonic()) - start < timeout:
        j.require_fixture_foreground()
        png = screenshot(j.adb)
        # Each sample is bracketed by stable UI dumps; reuse the previous dump
        # rather than doing two expensive UiAutomator calls per frame.
        if live_page_geometry(active_ui(j.adb), page) != geometry:
            raise HarnessError("Live viewer page geometry changed during sampling")
        if size is None:
            size = png_dimensions(png)
            rect = live_media_rect(geometry[-1], size)
            report["media_rect"] = list(rect)
        elif png_dimensions(png) != size:
            raise HarnessError("Live viewer screen dimensions changed during sampling")
        state = live_frame_color(png, rect)
        samples.append({"seconds": round(now - start, 3), "pattern": state})
        if len(samples) == 1 or samples[-2]["pattern"] != state:
            (j.directory / f"{phase}-{len(samples):02d}-{state}.png").write_bytes(png)
        if page == 2:
            if state != "static":
                raise HarnessError("static picture did not retain its own still image")
            if static_since is None:
                static_since = now
            elif now - static_since >= STAGE_SECONDS * len(STAGES):
                return
        elif state == cover:
            if progress == len(expected):
                consecutive_cover += 1
                if consecutive_cover == 2:
                    return
            elif progress:
                raise HarnessError("Live Photo returned to its cover before all motion stages")
        else:
            consecutive_cover = 0
            if progress < len(expected) and state == expected[progress]:
                progress += 1
            elif progress and state == expected[progress - 1]:
                pass
            elif state != "unknown":
                raise HarnessError(f"unexpected Live Photo pattern {state} on page {page}")
        time.sleep(.25)
    raise HarnessError("Live Photo did not show all ordered motion stages and restore its own cover")


def live_photo(j):
    body = "动态照片验收 livefixture"
    xml = search_fixture(j, "livefixture", body)
    tiles = matching_nodes(xml, "播放动态照片")
    if len(tiles) != 2:
        raise HarnessError("expected two distinct Live Photo tiles")
    tap_node(j, min(tiles, key=lambda node: node_bounds(node)[0]))
    xml = j.wait("关闭", "1 / 3", "LIVE")
    sample_live_motion(j, "first-live", 1, xml)
    width, height = png_dimensions(screenshot(j.adb))
    def next_page():
        j.adb.shell("input", "swipe", str(width*8//10), str(height//2), str(width*2//10), str(height//2), "450")
    next_page()
    xml = j.check("static-page", "关闭", "2 / 3", "全屏图片", absent=("LIVE", "LIVE 重试"))
    sample_live_motion(j, "static-still", 2, xml)
    next_page()
    xml = j.wait("关闭", "3 / 3", "LIVE")
    sample_live_motion(j, "second-live", 3, xml)
    j.tap("关闭")
    j.check("live-return", body, absent=("LIVE 重试", "3 / 3"))


def live_first_stream_events(j):
    j.require_fixture_foreground()
    log = j.adb.text("logcat", "-d", "-v", "brief", "-T", j.launch_since,
                     f"--pid={j.fixture_pid}", "WeiboFixture:D", "*:S")
    j.require_fixture_foreground()
    return re.findall(r"live_first_stream=(rejected|accepted)\s*$", log, re.M)


def open_failed_live(j):
    body = "动态照片验收 livefixture"
    xml = search_fixture(j, "livefixture", body)
    tiles = matching_nodes(xml, "播放动态照片")
    if len(tiles) != 2:
        raise HarnessError("expected two distinct Live Photo tiles")
    tap_node(j, min(tiles, key=lambda node: node_bounds(node)[0]))
    start = time.monotonic()
    samples = []
    while True:
        xml = j.wait("关闭", "1 / 3", "LIVE 重试", "全屏图片", absent=("LIVE",))
        images = matching_nodes(xml, "全屏图片")
        if len(images) != 1:
            raise HarnessError("failed Live page must retain exactly one cover")
        png = screenshot(j.adb)
        rect = live_media_rect(node_bounds(images[0]), png_dimensions(png))
        if live_frame_color(png, rect) != "first-cover":
            raise HarnessError("failed Live page displayed the wrong cover")
        events = live_first_stream_events(j)
        if not events or any(event != "rejected" for event in events):
            raise HarnessError("expected rejected requests and no accepted stream before retry")
        filename = j.save_checkpoint_png(f"live-failure-cover-{len(samples)}", png)
        samples.append({"seconds": round(time.monotonic() - start, 3), "rect": list(rect),
                        "screenshot": filename, "sha256": hashlib.sha256(png).hexdigest()})
        if len(samples) >= 2 and samples[-1]["seconds"] >= 3:
            break
        if time.monotonic() - start > 12:
            raise HarnessError("failure cover did not remain stable")
        time.sleep(.25)
    j.steps.append({"checkpoint": "live-failed-cover", "samples": samples, "stream_events": events})
    return events


def release_live_fixture(j):
    from urllib.request import Request, urlopen

    j.require_fixture_foreground()
    port = j.adb.text("forward", "tcp:0", "tcp:18765").strip()
    if not re.fullmatch(r"[1-9]\d{0,4}", port) or int(port) > 65535:
        raise HarnessError("invalid isolated fixture forwarding port")
    try:
        with urlopen(Request(f"http://127.0.0.1:{port}/fixture/live/release", data=b"", method="POST"), timeout=5) as reply:
            if json.loads(reply.read()) != {"ok": 1}:
                raise HarnessError("isolated fixture release failed")
    finally:
        j.adb.text("forward", "--remove", f"tcp:{port}")
    j.require_fixture_foreground()


def live_single_failure(j):
    body = "动态照片验收 livefixture"
    xml = search_fixture(j, "livefixture", body)
    tiles = matching_nodes(xml, "播放动态照片")
    if len(tiles) != 2:
        raise HarnessError("expected two distinct Live Photo tiles")
    tap_node(j, min(tiles, key=lambda node: node_bounds(node)[0]))
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        xml = active_ui(j.adb)
        events = live_first_stream_events(j)
        if events and events[0] == "rejected" and ("accepted" in events or matching_nodes(xml, "LIVE 重试")):
            j.steps.append({"checkpoint": "live-single-404-observation", "stream_events": events,
                            "retry_visible": bool(matching_nodes(xml, "LIVE 重试"))})
            j.check("live-single-404-state", "关闭", "1 / 3")
            j.tap("关闭")
            return
        time.sleep(.25)
    raise HarnessError("single 404 produced no observable recovery or failure")


def live_failure(j):
    body = "动态照片验收 livefixture"
    rejected = open_failed_live(j)
    release_live_fixture(j)
    j.wait("关闭", "1 / 3", "LIVE 重试", "全屏图片", absent=("LIVE",))
    if live_first_stream_events(j) != rejected:
        raise HarnessError("stream requested before explicit user retry")
    j.tap("LIVE 重试")
    xml = j.wait("关闭", "1 / 3", "LIVE", absent=("LIVE 重试",))
    sample_live_motion(j, "live-manual-retry", 1, xml)
    events = live_first_stream_events(j)
    if events[:len(rejected)] != rejected or not events[len(rejected):] or any(
            event != "accepted" for event in events[len(rejected):]):
        raise HarnessError("manual retry did not recover the failed stream")
    width, height = png_dimensions(screenshot(j.adb))
    j.adb.shell("input", "swipe", str(width*8//10), str(height//2), str(width*2//10), str(height//2), "450")
    xml = j.check("live-failure-static", "关闭", "2 / 3", "全屏图片", absent=("LIVE", "LIVE 重试"))
    sample_live_motion(j, "live-failure-static-still", 2, xml)
    if live_first_stream_events(j) != events:
        raise HarnessError("static picture inherited the previous stream request")
    j.steps.append({"checkpoint": "live-manual-recovery", "stream_events": events})
    j.tap("关闭")
    j.check("live-failure-return", body, absent=("LIVE 重试", "2 / 3"))


def live_failure_leave(j):
    rejected = open_failed_live(j)
    width, height = png_dimensions(screenshot(j.adb))
    j.adb.shell("input", "swipe", str(width*8//10), str(height//2), str(width*2//10), str(height//2), "450")
    xml = j.check("failed-live-leave-static", "关闭", "2 / 3", "全屏图片", absent=("LIVE", "LIVE 重试"))
    sample_live_motion(j, "failed-live-leave-still", 2, xml)
    if live_first_stream_events(j) != rejected:
        raise HarnessError("leaving the failed page requested its stream again")
    j.adb.shell("input", "swipe", str(width*8//10), str(height//2), str(width*2//10), str(height//2), "450")
    xml = j.wait("关闭", "3 / 3", "LIVE", absent=("LIVE 重试",))
    sample_live_motion(j, "failed-live-other-stream", 3, xml)
    if live_first_stream_events(j) != rejected:
        raise HarnessError("another Live Photo requested the failed page's stream")
    j.tap("关闭")
    j.check("failed-live-leave-return", "动态照片验收 livefixture", absent=("LIVE 重试", "3 / 3"))


SCENARIOS = {"drawer": drawer, "groups": groups, "messages": messages,
             "discover": discover, "settings": settings, "reading": reading, "detail": detail,
             "portrait": portrait, "repost-media": repost_media,
             "self-profile": self_profile, "public-profile": public_profile,
             "text-selection": text_selection, "reverse-refresh": reverse_refresh, "reverse-insert": reverse_insert,
             "hot-preview": hot_preview, "hide-hot": hide_hot, "dock-motion": dock_motion,
             "hide-hot-search": hide_hot_search, "comment-like": comment_like, "gif-policy": gif_policy,
             "compose-draft": compose_draft, "subfloor-history": subfloor_history, "media-viewer": media_viewer,
             "video-audio-fallback": video_audio_fallback, "video-player": video_player, "dm-chat": dm_chat, "dm-read-versions": dm_read_versions,
             "dm-send-rejected": dm_send_rejected, "dm-sent-read-rejected": dm_sent_read_rejected,
             "dm-404": dm_404, "secondary-pages": secondary_pages,
             "live-photo": live_photo, "live-failure": live_failure, "saved-posts": saved_posts,
             "live-failure-leave": live_failure_leave,
             "live-single-failure": live_single_failure,
             "message-categories": message_categories,
             "privacy-message-settings": privacy_message_settings, "local-management": local_management,
             "account-entry": account_entry, "like-rejected": like_rejected}

ISOLATED_SCENARIOS = {"video-audio-fallback", "text-selection", "detail", "reverse-insert", "compose-draft", "subfloor-history", "media-viewer",
                      "video-player", "dm-chat", "dm-read-versions", "secondary-pages", "portrait", "dm-404", "live-photo", "saved-posts",
                      "message-categories", "privacy-message-settings", "local-management", "account-entry", "like-rejected"}
ISOLATED_SCENARIOS.update({"dm-send-rejected", "dm-sent-read-rejected"})
ISOLATED_SCENARIOS.update({"live-failure", "live-failure-leave", "live-single-failure"})


def capture_failure(j, result, prefix="failure"):
    try:
        j.require_fixture_foreground()
    except HarnessError as error:
        result["failure_visuals_skipped"] = str(error)
        return
    for key, filename, capture in (
        ("failure_screenshot", f"{prefix}.png", screenshot),
        ("failure_xml", f"{prefix}.xml", dump_ui),
    ):
        try:
            j.require_fixture_foreground()
            data = capture(j.adb)
            j.require_fixture_foreground()
            if key == "failure_xml":
                app_nodes(data)
            (j.directory / filename).write_bytes(data)
            result[key] = filename
        except (HarnessError, OSError) as error:
            result[key + "_error"] = str(error)


def run(adb, output, names, reference_apk=None):
    # AVD identity, not the ephemeral serial, identifies the test device.
    avd = adb.text("emu", "avd", "name").splitlines()
    if not avd or avd[0].strip() != "weibo_api35":
        raise HarnessError("UI journeys require the weibo_api35 test emulator")
    output.mkdir(parents=True, exist_ok=True)
    report = {"source": "synthetic loopback", "visual_review": "unverified", "scenarios": []}
    if {"dm-404", "dm-chat", "dm-read-versions", "like-rejected", "dm-send-rejected",
        "dm-sent-read-rejected", "live-failure", "live-failure-leave", "live-single-failure"}.intersection(names):
        apk = reference_apk or Path(__file__).resolve().parents[1] / "app/build/outputs/apk/debug/app-debug.apk"
        report["apk_sha256"] = installed_apk_identity(adb, apk)
    for name in names:
        directory = output / name
        directory.mkdir(exist_ok=True)
        j = Journey(adb, directory)
        result = {"name": name, "steps": j.steps, "passed": False}
        result["navigation"] = j.navigation
        since = None
        pids = set()
        try:
            since = logcat_start(adb)
            if name == "dm-404":
                j.start(isolated_loopback=True, dm_404=True)
            elif name == "dm-read-versions":
                j.start(isolated_loopback=True, dm_read_stage="initial", fail_once="dm-history")
            elif name == "like-rejected":
                j.start(isolated_loopback=True, fail_once="like")
            elif name == "saved-posts":
                j.start(isolated_loopback=True, fail_once="unfavorite")
            elif name == "dm-send-rejected":
                j.start(isolated_loopback=True, fail_once="dm-send")
            elif name == "dm-sent-read-rejected":
                j.start(isolated_loopback=True, fail_once="dm-after-send-history")
            elif name in {"live-failure", "live-failure-leave"}:
                j.start(isolated_loopback=True, fail_once="live-held")
            elif name == "live-single-failure":
                j.start(isolated_loopback=True, fail_once="live-first")
            else:
                j.start(isolated_loopback=name in ISOLATED_SCENARIOS)
            pids = app_pids(adb)
            SCENARIOS[name](j)
            result["passed"] = True
        except HarnessError as error:
            result["error"] = str(error)
        pids.update(j.fixture_pids)
        if since is not None:
            try:
                logs = collect_app_logs(adb, since, pids)
                result["logs"] = logs
                if logs["crash_signals"] or logs["anr_signals"] or logs["credential_matches"]:
                    result["passed"] = False
                    result.setdefault("error", "app crash, ANR or credential signal detected")
                if name in {"video-player", "video-audio-fallback"} and not any(decoder["first_frame"] for decoder in logs["video_decoders"]):
                    result["passed"] = False
                    result.setdefault("error", "no decoded video first frame observed")
            except HarnessError as error:
                result["passed"] = False
                result["logs_error"] = str(error)
                result.setdefault("error", "failed to collect scoped app logs")
        if not result["passed"]:
            capture_failure(j, result)
        report["scenarios"].append(result)
        write_json(output / "journeys.json", report)
        print(f"{name}: {'PASS' if result['passed'] else result['error']}", flush=True)
    return 0 if all(case["passed"] for case in report["scenarios"]) else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--scenario", action="append", choices=SCENARIOS)
    parser.add_argument("--output-dir", type=Path, default=Path("artifacts/ui-journeys"))
    parser.add_argument("--reference-apk", type=Path, help="APK whose SHA256 must match the installed DM 404 test package")
    options = parser.parse_args()
    try:
        adb = Adb(find_adb(), options.serial)
        return run(adb, options.output_dir, options.scenario or list(SCENARIOS), options.reference_apk)
    except HarnessError as error:
        print(f"Error: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
