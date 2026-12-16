import unittest
import json
import hashlib
from io import BytesIO
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from tempfile import TemporaryDirectory
from threading import Thread
from unittest.mock import Mock, call, patch

from verify_emulator_matrix import HarnessError, PACKAGE
from verify_ui_journeys import (Journey, assert_reading_anchor, assert_selected_clip, await_fixture_ready, clickable_point,
                               dismiss_immersive_prompt, editable_nodes, installed_apk_identity,
                               live_frame_color, matches_dm_404_diagnostic, reading_layout, run, sample_live_motion, save_quality_image,
                               scroll_to_clickable, search_fixture, tap_point, matching_nodes, switch_nodes, saved_posts,
                               notification_expected, selected_action, like_state, matches_single_like_action)
from verify_ui_journeys import assert_no_unread_total, require_app_foreground
from verify_ui_journeys import copy_selected_text, standard_copy_target, wait_clipboard_overlay_clear, read_comment_clipboard
from verify_ui_journeys import matches_dm_write_fault
from verify_ui_journeys import live_page_geometry
from verify_ui_journeys import release_live_fixture
from verify_ui_journeys import account_entry, cleanup_quality_images, tap_video_control
from verify_image_request_trial import check as check_image_request_trial


def tree(*nodes):
    return ('<hierarchy>' + ''.join(nodes) + '</hierarchy>').encode()


def node(text='', desc='', bounds='[10,20][50,60]', package=PACKAGE):
    return f'<node package="{package}" text="{text}" content-desc="{desc}" bounds="{bounds}"/>'


class SelectorTest(unittest.TestCase):
    def test_live_release_parses_response_and_removes_forwarding(self):
        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                self.server.received.append(self.path)
                self.send_response(200)
                self.end_headers()
                self.wfile.write(json.dumps(dict(ok=1)).encode())

        with HTTPServer(('127.0.0.1', 0), Handler) as server:
            server.received = []
            thread = Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                journey = Mock()
                journey.adb.text.side_effect = [str(server.server_port), '']
                release_live_fixture(journey)
                self.assertEqual(['/fixture/live/release'], server.received)
                self.assertEqual(2, journey.require_fixture_foreground.call_count)
                self.assertEqual([
                    call('forward', 'tcp:0', 'tcp:18765'),
                    call('forward', '--remove', f'tcp:{server.server_port}'),
                ], journey.adb.text.call_args_list)
            finally:
                server.shutdown()
                thread.join()

    def test_repeated_checkpoints_keep_each_png_and_never_overwrite_previous_run(self):
        from PIL import Image

        def png(color):
            stream = BytesIO()
            Image.new('RGB', (100, 100), color).save(stream, format='PNG')
            return stream.getvalue()

        frames = [png('red'), png('blue'), png('green')]
        xml = tree(node('消息'))
        with TemporaryDirectory() as directory:
            path = Path(directory)
            first = Journey(Mock(), path)
            second = Journey(Mock(), path)
            with patch.object(Journey, 'require_fixture_foreground'), \
                    patch('verify_ui_journeys.active_ui', return_value=xml), \
                    patch('verify_ui_journeys.screenshot', side_effect=frames):
                first.check('same', '消息')
                first.check('same', '消息')
                second.check('same', '消息')
            steps = first.steps + second.steps
            self.assertEqual(['same'] * 3, [step['checkpoint'] for step in steps])
            self.assertEqual('same.png', steps[0]['screenshot'])
            self.assertEqual(3, len({step['screenshot'] for step in steps}))
            for step, frame in zip(steps, frames):
                self.assertEqual(frame, (path / step['screenshot']).read_bytes())
                self.assertEqual(hashlib.sha256(frame).hexdigest(), step['sha256'])

    def test_bulk_acknowledgement_rejects_even_one_remaining_unread(self):
        assert_no_unread_total(tree(node('消息')))
        for count in (1, 6, 7, 8, 12):
            with self.subTest(count=count), self.assertRaises(HarnessError):
                assert_no_unread_total(tree(node(desc=f'未读消息 {count} 条')))

    def test_exact_semantic_label_and_app_package(self):
        xml = tree(node('微博正文'), node(desc='微博'), node('微博', package='android'))
        self.assertEqual((30, 40), tap_point(xml, '微博'))
        self.assertEqual(1, len(matching_nodes(xml, '微博')))

    def test_notification_category_requires_own_body_not_only_title(self):
        correct = tree(node('@我的 1'), node('合成提及通知'))
        wrong = tree(node('@我的 1'), node('合成评论通知'))
        mixed = tree(node('@我的 1'), node('合成提及通知'), node('合成点赞通知'))
        self.assertTrue(all(notification_expected(correct, '@我的').values()))
        self.assertFalse(all(notification_expected(wrong, '@我的').values()))
        self.assertFalse(all(notification_expected(mixed, '@我的').values()))

    def test_selected_action_reads_only_the_actual_clickable_target(self):
        parent = f'<node package="{PACKAGE}" clickable="true" enabled="true" selected="false" bounds="[0,0][100,100]">'
        child = f'<node package="{PACKAGE}" content-desc="点赞" selected="true" bounds="[10,10][80,80]"/>'
        self.assertTrue(selected_action(tree(parent + child + '</node>'), '点赞')[1])
        other = f'<node package="{PACKAGE}" selected="true" content-desc="收藏" bounds="[100,0][200,100]"/>'
        self.assertFalse(selected_action(tree(parent + node(desc='点赞') + '</node>', other), '点赞')[1])
        checked = parent.replace('selected="false"', 'selected="false" checkable="true" checked="true"')
        self.assertTrue(selected_action(tree(checked + node(desc='点赞') + '</node>'), '点赞')[1])
        unchecked = checked.replace('checked="true"', 'checked="false"')
        self.assertFalse(selected_action(tree(unchecked + node(desc='点赞') + '</node>'), '点赞')[1])

    def test_video_clip_selection_requires_exactly_one_real_target(self):
        def clip(label, checked, bounds):
            return (f'<node package="{PACKAGE}" clickable="true" enabled="true" selected="false" '
                    f'checkable="true" checked="{checked}" bounds="{bounds}">' + node(label) + '</node>')
        a = clip('视频 1', 'false', '[0,0][100,100]')
        b = clip('视频 2', 'true', '[100,0][200,100]')
        assert_selected_clip(tree(a, b), '视频 2', '视频 1')
        for xml in (tree(a.replace('checked="false"', 'checked="true"'), b),
                    tree(a, b.replace('checked="true"', 'checked="false"')), tree(a, b, b)):
            with self.assertRaises(HarnessError):
                assert_selected_clip(xml, '视频 2', '视频 1')

    def test_like_rollback_requires_both_heart_and_count_on_same_target(self):
        parent = f'<node package="{PACKAGE}" clickable="true" enabled="true" bounds="[0,0][100,100]" '
        label = node(desc='点赞')
        def state(selected, count):
            return tree(parent + f'checkable="true" checked="{selected}">' + label
                        + (node(str(count)) if count else '') + '</node>', node('99'))
        self.assertEqual((False, 0), like_state(state('false', 0)))
        self.assertEqual((True, 1), like_state(state('true', 1)))
        self.assertNotEqual((False, 0), like_state(state('false', 1)))
        self.assertNotEqual((False, 0), like_state(state('true', 0)))

    def test_like_action_diagnostic_is_exact_once_after_ready_for_same_pid(self):
        ready = 'D/WeiboFixture( 42): fixture_ready\r\n'
        set_action = 'D/WeiboFixture( 42): interaction=like_set response=true\r\n'
        cancel = set_action.replace('like_set', 'like_cancel')
        other = set_action.replace('( 42)', '( 43)')
        self.assertTrue(matches_single_like_action(ready + other + set_action, 42))
        for log in (ready, set_action + ready, ready + other, ready + set_action * 2,
                    ready + set_action + cancel, ready + set_action + ready + set_action,
                    ready + set_action.replace('true', 'false'),
                    ready + set_action + set_action.replace('true', 'false')):
            self.assertFalse(matches_single_like_action(log, 42), log)

    def test_dm_write_fault_diagnostic_requires_exact_same_process_order(self):
        ready = 'D/WeiboFixture( 42): fixture_ready\n'
        accepted = 'D/WeiboFixture( 42): dm_write=accepted\n'
        rejected = 'D/WeiboFixture( 42): dm_write=rejected\n'
        read = 'D/WeiboFixture( 42): dm_read=rejected\n'
        self.assertTrue(matches_dm_write_fault(ready + rejected, 42, False))
        self.assertTrue(matches_dm_write_fault(ready + accepted + read, 42, True))
        for log in (ready, ready + accepted, ready + read + accepted,
                    ready + accepted * 2 + read, ready + accepted + read * 2,
                    accepted + ready + read, ready + accepted + read.replace('42', '43')):
            self.assertFalse(matches_dm_write_fault(log, 42, True), log)
        self.assertFalse(matches_dm_write_fault(ready + rejected + accepted, 42, False))

    def test_ambiguous_missing_or_empty_controls_are_not_tapped(self):
        for xml in (tree(node('搜索'), node(desc='搜索')),
                    tree(node('搜索微博')),
                    tree(node('搜索', bounds='[0,0][0,30]'))):
            with self.subTest(xml=xml), self.assertRaises(HarnessError):
                tap_point(xml, '搜索')

    def test_saved_tab_tap_distinguishes_text_from_card_action_description(self):
        for label in ('评论', '收藏'):
            tab = node(text=label, bounds='[700,302][1037,428]')
            action = node(desc=label, bounds='[302,1919][540,2045]')
            for xml in (tree(tab, action), tree(action, tab)):
                with self.subTest(label=label, xml=xml):
                    j = Journey(Mock(), None)
                    with patch('verify_ui_journeys.active_ui', return_value=xml):
                        j.tap(label, text_only=True)
                    j.adb.shell.assert_called_once_with('input', 'tap', '868', '365')
                    with self.assertRaisesRegex(HarnessError, 'found 2'):
                        tap_point(xml, label)

    def test_saved_tab_tap_rejects_duplicate_or_missing_text_labels(self):
        action = node(desc='评论')
        tab = node(text='评论')
        other_tab = node(text='评论', bounds='[100,20][150,60]')
        for xml, count in ((tree(action, tab, other_tab), 2), (tree(action), 0)):
            with self.subTest(count=count):
                j = Journey(Mock(), None)
                with patch('verify_ui_journeys.active_ui', return_value=xml):
                    with self.assertRaisesRegex(HarnessError, f'found {count}\\)'):
                        j.tap('评论', text_only=True)
                j.adb.shell.assert_not_called()

    def test_duplicate_fullscreen_labels_share_one_clickable_ancestor(self):
        xml = tree(f'<node package="{PACKAGE}" clickable="true" enabled="true" bounds="[807,922][1007,1048]">'
                   + node(desc='退出全屏', bounds='[807,922][1007,1048]')
                   + node(text='退出全屏', bounds='[839,961][975,1010]') + '</node>')
        self.assertEqual((907, 985), clickable_point(xml, '退出全屏'))
        independent = tree(*(f'<node package="{PACKAGE}" clickable="true" enabled="true" '
                              f'content-desc="退出全屏" bounds="{bounds}"/>'
                              for bounds in ('[807,922][1007,1048]', '[1010,922][1210,1048]')))
        with self.assertRaisesRegex(HarnessError, 'exactly one clickable target'):
            clickable_point(independent, '退出全屏')

    def test_about_row_at_bottom_is_inside_actual_viewport(self):
        row = f'<node package="{PACKAGE}" clickable="true" enabled="true" bounds="[58,2105][1022,2231]">' \
              + node('关于与帮助', bounds='[58,2142][238,2194]') + '</node>'
        viewport = f'<node package="{PACKAGE}" scrollable="true" bounds="[0,258][1080,2337]">{row}</node>'
        j = Journey(Mock(), None)
        with patch('verify_ui_journeys.active_ui', return_value=tree(viewport)):
            scroll_to_clickable(j, '关于与帮助')
        j.adb.shell.assert_called_once_with('input', 'tap', '540', '2168')
        overlay = f'<node package="{PACKAGE}" clickable="true" enabled="true" bounds="[200,2100][880,2300]"/>'
        with self.assertRaisesRegex(HarnessError, 'obscured'):
            clickable_point(tree(viewport, overlay), '关于与帮助', (0, 258, 1080, 2337))
        with self.assertRaisesRegex(HarnessError, 'outside visible viewport'):
            clickable_point(tree(viewport), '关于与帮助', (0, 258, 1080, 2000))

    def test_short_directory_can_tap_visible_row_without_scrollable_node(self):
        row = f'<node package="{PACKAGE}" clickable="true" enabled="true" bounds="[58,2105][1022,2231]">' \
              + node('关于与帮助', bounds='[58,2142][238,2194]') + '</node>'
        j = Journey(Mock(), None)
        with patch('verify_ui_journeys.active_ui', return_value=tree(row)):
            scroll_to_clickable(j, '关于与帮助')
        j.adb.shell.assert_called_once_with('input', 'tap', '540', '2168')
        with patch('verify_ui_journeys.active_ui', return_value=tree(node('设置'))):
            with self.assertRaises(HarnessError):
                scroll_to_clickable(j, '关于与帮助')
        j.adb.shell.assert_called_once_with('input', 'tap', '540', '2168')

    def test_reading_anchor_uses_whole_card_and_rejects_visible_but_displaced_post(self):
        def layout(first, second):
            y = int(first.split(',')[1].split(']')[0])
            return reading_layout(tree(f'<node package="{PACKAGE}" scrollable="true" bounds="[0,258][1080,2337]">'
                                       f'<node package="{PACKAGE}" resource-id="fixture_post_995" bounds="{first}">'
                                       + node('四图宫格的离线样本。', bounds=f'[64,{y+50}][800,{y+100}]') + '</node>'
                                       f'<node package="{PACKAGE}" resource-id="fixture_post_994" bounds="{second}"/>'
                                       '</node>'))
        before = layout('[32,450][1048,1710]', '[32,1730][1048,2050]')
        self.assertEqual('995', before['anchor_id'])
        assert_reading_anchor(before, layout('[32,451][1048,1711]', '[32,1731][1048,2051]'))
        with self.assertRaisesRegex(HarnessError, 'shifted'):
            assert_reading_anchor(before, layout('[32,650][1048,1910]', '[32,1930][1048,2250]'))
        with self.assertRaisesRegex(HarnessError, 'focus changed'):
            assert_reading_anchor(before, layout('[32,1500][1048,2337]', '[32,1050][1048,1490]'))

    def test_tall_card_same_clipped_bounds_cannot_hide_content_shift(self):
        def layout(body, media):
            return reading_layout(tree(f'<node package="{PACKAGE}" scrollable="true" bounds="[0,258][1080,2337]">'
                                       f'<node package="{PACKAGE}" resource-id="fixture_post_995" bounds="[0,258][1080,2337]">'
                                       + node('四图宫格的离线样本。', bounds=body)
                                       + node(desc='查看图片 1', bounds=media) + '</node></node>'))
        before = layout('[64,400][800,460]', '[64,500][1000,1100]')
        same = layout('[64,401][800,461]', '[64,501][1000,1101]')
        assert_reading_anchor(before, same)
        shifted = layout('[64,750][800,810]', '[64,850][1000,1450]')
        self.assertEqual(before['anchor_bounds'], shifted['anchor_bounds'])
        with self.assertRaisesRegex(HarnessError, 'content shifted by 350px'):
            assert_reading_anchor(before, shifted)
        clipped = layout('[64,258][800,280]', '[64,258][1000,2337]')
        with self.assertRaisesRegex(HarnessError, 'no shared unclipped'):
            assert_reading_anchor(before, clipped)

    def test_switch_uses_checkable_parent_not_description_child(self):
        xml = tree(f'<node package="{PACKAGE}" checkable="true" checked="true">'
                   + node(desc='开关') + '</node>', node('开关'))
        matches = switch_nodes(xml, '开关')
        self.assertEqual(1, len(matches))
        self.assertEqual('true', matches[0].get('checked'))

    def test_editable_selector_requires_actual_editable_focused_value(self):
        xml = tree(node(text='query', desc='搜索微博'),
                   f'<node package="{PACKAGE}" class="android.widget.EditText" '
                   'text="query" content-desc="搜索微博" focused="true" bounds="[10,20][50,60]"/>',
                   f'<node package="{PACKAGE}" class="android.widget.EditText" '
                   'text="old" content-desc="搜索微博" focused="false" bounds="[10,20][50,60]"/>')
        self.assertEqual(1, len(editable_nodes(xml, '搜索微博', focused=True, text='query')))
        self.assertEqual([], editable_nodes(xml, '搜索微博', focused=True, text='old'))

    def test_editor_text_entry_hits_placeholder_and_requires_focus_before_typing(self):
        empty = tree('<node package="com.weiboreopen.app" class="android.widget.EditText" '
                     'focused="false" text="" bounds="[42,301][1038,2042]">'
                     + node('分享新鲜事…', bounds='[42,301][246,353]') + '</node>')
        focused = empty.replace(b'focused="false"', b'focused="true"')
        entered = focused.replace(b'text=""', b'text="syntheticdraft02"', 1)
        j = Journey(Mock(), None)
        with patch('verify_ui_journeys.active_ui', side_effect=[empty, empty, focused, entered]):
            j.enter_text('syntheticdraft02', input_label='分享新鲜事…')
        self.assertEqual([call('input', 'tap', '144', '327'), call('input', 'text', 'syntheticdraft02')],
                         j.adb.shell.call_args_list)
        j = Journey(Mock(), None)
        with patch('verify_ui_journeys.active_ui', return_value=empty), \
                patch('verify_ui_journeys.time.monotonic', side_effect=[0, 0, 0, 13]), \
                self.assertRaisesRegex(HarnessError, 'focused editable'):
            j.enter_text('syntheticdraft02', input_label='分享新鲜事…')
        j.adb.shell.assert_called_once_with('input', 'tap', '144', '327')

    def test_saved_comment_search_targets_the_editable_when_hint_is_duplicated(self):
        journey = Mock()
        editable = (f'<node package="{PACKAGE}" class="android.widget.EditText" '
                    'focused="false" text="" bounds="[20,50][220,100]">')
        empty = tree(editable + node(desc='搜索评论', bounds='[20,52][220,98]')
                     + node('搜索评论', bounds='[20,58][80,90]') + '</node>')
        focused = empty.replace(b'focused="false"', b'focused="true"')
        entered = focused.replace(b'text=""', b'text="barabcd1234"', 1).replace(
            node('搜索评论', bounds='[20,58][80,90]').encode(), b'')
        journey.enter_text = Journey(journey.adb, None).enter_text
        with patch('verify_ui_journeys.uuid.uuid4', return_value=Mock(hex='abcd1234')), \
                patch('verify_ui_journeys.search_fixture'), \
                patch('verify_ui_journeys.drawer_page'), \
                patch('verify_ui_journeys.selected_action', return_value=(None, True)), \
                patch('verify_ui_journeys.active_ui', side_effect=[empty, focused, entered]):
            saved_posts(journey)
        self.assertNotIn(call('搜索评论'), journey.tap.call_args_list)
        self.assertEqual([call('input', 'tap', '120', '75'), call('input', 'text', 'barabcd1234')],
                         journey.adb.shell.call_args_list[-2:])

    def test_copy_resolves_only_unique_android_toolbar_target(self):
        def toolbar(label, package=PACKAGE, bounds='[20,40][80,90]'):
            return (f'<node package="{package}" clickable="true" enabled="true" bounds="{bounds}">'
                    f'<node package="{package}" resource-id="android:id/floating_toolbar_menu_item_text" '
                    f'text="{label}" bounds="{bounds}"/></node>')
        for label, package in (('Copy', 'android'), ('复制', PACKAGE)):
            with self.subTest(label=label):
                xml = tree(toolbar(label, package), toolbar(label, 'unrelated.app'))
                self.assertEqual(package, standard_copy_target(xml).get('package'))
                j = Mock()
                with patch('verify_ui_journeys.dump_ui', return_value=xml):
                    copy_selected_text(j)
                j.adb.shell.assert_called_once_with('input', 'tap', '50', '65')
        with self.assertRaisesRegex(HarnessError, 'ambiguous'):
            standard_copy_target(tree(toolbar('Copy'), toolbar('复制', bounds='[90,40][150,90]')))
        j = Mock()
        with patch('verify_ui_journeys.dump_ui', return_value=tree(node('Copy'))):
            copy_selected_text(j)
        j.adb.shell.assert_called_once_with('input', 'keyevent', 'KEYCODE_COPY')

    def test_clipboard_window_must_disappear_before_reader_opens(self):
        j = Mock()
        overlay = '  Window #3 Window{abc u0 ClipboardOverlay}:\n'
        j.adb.shell.side_effect = [overlay, overlay, '', '', '']
        clock = iter(range(20))
        with patch('verify_ui_journeys.time.monotonic', side_effect=lambda: next(clock)), \
                patch('verify_ui_journeys.time.sleep'):
            wait_clipboard_overlay_clear(j)
        self.assertGreaterEqual(j.adb.shell.call_count, 4)
        self.assertTrue(all(c == call('dumpsys', 'window', 'windows') for c in j.adb.shell.call_args_list))
        j = Mock()
        j.adb.shell.return_value = overlay
        clock = iter(range(20))
        with patch('verify_ui_journeys.time.monotonic', side_effect=lambda: next(clock)), \
                patch('verify_ui_journeys.time.sleep'), self.assertRaisesRegex(HarnessError, 'did not clear'):
            read_comment_clipboard(j, 'selectiontail', 'partial')
        j.tap.assert_not_called()

    def test_comment_reader_requires_matching_actual_focused_editor(self):
        xml = tree(node(desc='评论内容', bounds='[10,20][50,60]'),
                   '<node package="com.weiboreopen.app" class="android.widget.EditText" '
                   'focused="true" text="" bounds="[10,20][50,60]"/>')
        j = Mock()
        j.wait.return_value = xml
        j.wait_editable.return_value = editable_nodes(xml, focused=True, text='')[0]
        with patch('verify_ui_journeys.wait_clipboard_overlay_clear'):
            read_comment_clipboard(j, 'selectiontail', 'partial')
        j.adb.shell.assert_any_call('input', 'keyevent', 'KEYCODE_PASTE')
        j.wait_editable.assert_any_call(focused=True, text='selectiontail')
        self.assertEqual([call('input', 'keyevent', 'KEYCODE_PASTE'),
                          call('input', 'keycombination', 'KEYCODE_CTRL_LEFT', 'KEYCODE_A'),
                          call('input', 'keyevent', 'KEYCODE_DEL')], j.adb.shell.call_args_list)
        j.check.assert_called_with('partial-reader-cleared', '写评论…')
        j.reset_mock()
        j.wait.return_value = tree(node(desc='评论内容', bounds='[80,20][120,60]'))
        with patch('verify_ui_journeys.wait_clipboard_overlay_clear'), \
                self.assertRaisesRegex(HarnessError, 'not the comment editor'):
            read_comment_clipboard(j, 'selectiontail', 'partial')
        j.adb.shell.assert_not_called()

    def test_live_frames_require_ordered_motion_on_the_expected_page_and_media(self):
        from io import BytesIO
        from PIL import Image
        from live_fixture_media import pattern

        def image(asset, stage=None):
            return pattern(asset, stage).resize((160, 90), Image.Resampling.NEAREST)

        def frame(media, offset=0):
            screen = Image.new('RGB', (160, 300))
            screen.paste(media, (0, 105 + offset))
            stream = BytesIO()
            screen.save(stream, format='PNG')
            return stream.getvalue()

        def page(number=1, viewport='[0,30][160,270]'):
            labels = [node(desc='关闭'), node(f'{number} / 3'), node(desc='全屏图片', bounds=viewport)]
            if number != 2:
                labels.append(node('LIVE'))
            return tree(*labels)

        def player_page(number=1, bounds='[0,105][160,195]'):
            player = (f'<node package="{PACKAGE}" class="android.view.View" bounds="[0,30][160,270]">'
                      f'<node package="{PACKAGE}" class="androidx.compose.ui.viewinterop.ViewFactoryHolder" bounds="{bounds}">'
                      f'<node package="{PACKAGE}" class="android.view.View" bounds="{bounds}"/>'
                      '</node></node>')
            return tree(node(desc='关闭'), node(f'{number} / 3'), node('LIVE'), player)

        self.assertEqual(live_page_geometry(page(), 1), live_page_geometry(player_page(), 1))
        for wrong in (player_page(bounds='[0,117][160,207]'), player_page(2),
                      player_page().replace(b'androidx.compose.ui.viewinterop.ViewFactoryHolder', b'android.view.SurfaceView')):
            with self.assertRaises(HarnessError):
                live_page_geometry(wrong, 2 if b'2 / 3' in wrong else 1)

        first = [frame(image('first', stage)) for stage in range(1, 5)]
        second = [frame(image('second', stage)) for stage in range(1, 5)]
        cover = frame(image('first-cover'))
        second_cover = frame(image('second-cover'))
        static = frame(image('static'))
        self.assertEqual('first-1', live_frame_color(frame(image('first', 1), offset=1), (0, 105, 160, 195)))
        with TemporaryDirectory() as directory:
            j = Mock(directory=Path(directory), steps=[])
            with patch('verify_ui_journeys.screenshot', side_effect=first + [cover, cover]), \
                    patch('verify_ui_journeys.active_ui', side_effect=[player_page()] * 4 + [page()] * 2), \
                    patch('verify_ui_journeys.time.monotonic', side_effect=range(100)), \
                    patch('verify_ui_journeys.time.sleep'):
                sample_live_motion(j, 'live', 1, player_page(), timeout=7)
        uniform_fade = [frame(Image.new('RGB', (160, 90), color)) for color in
                        ((255, 0, 0), (128, 64, 0), (2, 125, 0), (65, 127, 64), (128, 128, 128))]
        endpoint_fade = [frame(Image.blend(image('first', 1), image('first', 4), weight))
                         for weight in (0, .25, .5, .75, 1)]
        cases = {
            'valid-first': (first + [cover, cover], page(), True),
            'valid-second': (second + [second_cover, second_cover], page(3), True),
            'valid-static': ([static] * 21, page(2), True),
            'static-previous-video': ([static, first[0]], page(2), False),
            'static-previous-cover': ([static, cover], page(2), False),
            'missing-cover': (first + [first[-1]] * 3, page(), False),
            'global-fade': (uniform_fade, page(), False),
            'endpoint-fade': (endpoint_fade + [cover], page(), False),
            'first-frame-only': ([first[0]] * 4 + [cover], page(), False),
            'static-only': ([cover] * 5, page(), False),
            'wrong-order': ([first[0], first[2], first[1], first[3], cover], page(), False),
            'previous-video': (first + [second_cover], page(3), False),
            'wrong-cover': (first + [second_cover], page(), False),
            'wrong-page': (first + [cover], page(2), False),
            'shifted-media': ([frame(image('first', s), offset=12) for s in range(1, 5)] + [cover], page(), False),
            'changed-viewport': (first + [cover], page(viewport='[0,40][160,280]'), False),
        }
        for name, (frames, observed, passed) in cases.items():
            with self.subTest(name=name), TemporaryDirectory() as directory:
                expected_page = 3 if name in ('valid-second', 'previous-video') else (
                    2 if name in ('valid-static', 'static-previous-video', 'static-previous-cover') else 1)
                j = Mock(directory=Path(directory), steps=[])
                with patch('verify_ui_journeys.screenshot', side_effect=frames), \
                        patch('verify_ui_journeys.active_ui', return_value=observed), \
                        patch('verify_ui_journeys.time.monotonic', side_effect=range(100)), \
                        patch('verify_ui_journeys.time.sleep'):
                    if passed:
                        sample_live_motion(j, 'live', expected_page, page(expected_page), timeout=len(frames) + 1)
                    else:
                        with self.assertRaises(HarnessError):
                            sample_live_motion(j, 'live', expected_page, page(expected_page), timeout=len(frames) + 1)

    def test_live_fixture_has_distinct_paired_assets_and_expected_stills(self):
        from io import BytesIO
        from PIL import Image

        root = Path(__file__).resolve().parents[1] / 'fixtures' / 'sanitized'
        fixture = json.loads((root / 'visual.json').read_text(encoding='utf-8'))
        def find_pictures(value):
            if isinstance(value, dict):
                if 'pic_infos' in value and 'live-1' in value['pic_infos']:
                    return value['pic_infos']
                for child in value.values():
                    found = find_pictures(child)
                    if found is not None:
                        return found
            elif isinstance(value, list):
                for child in value:
                    found = find_pictures(child)
                    if found is not None:
                        return found
            return None

        pictures = find_pictures(fixture)
        self.assertIsNotNone(pictures)
        clips = []
        for key, expected in (('live-1', 'first-cover'), ('static', 'static'), ('live-2', 'second-cover')):
            with self.subTest(key=key):
                picture = pictures[key]
                cover_path = root / picture['largest']['url'].split('?')[0].lstrip('/')
                with Image.open(cover_path) as cover:
                    self.assertEqual((480, 270), cover.size)
                    screen = Image.new('RGB', (480, 600))
                    screen.paste(cover.convert('RGB'), (0, 165))
                    stream = BytesIO()
                    screen.save(stream, format='PNG')
                self.assertEqual(expected, live_frame_color(stream.getvalue(), (0, 165, 480, 435)))
                if key != 'static':
                    clips.append((root / picture['livephoto']['video_url'].lstrip('/')).read_bytes())
                else:
                    self.assertNotIn('livephoto', picture)
        self.assertNotEqual(*clips)


    def test_standalone_search_uses_real_edittext_when_hint_is_separate(self):
        # Recorded shape: title, EditText, adjacent hint View. Only EditText accepts input.
        def search_state(text='', focused=False, *extra):
            field = (f'<node package="{PACKAGE}" class="android.widget.EditText" '
                     f'text="{text}" content-desc="" focused="{str(focused).lower()}" '
                     'bounds="[138,302][1016,386]"/>')
            return tree(node(desc='返回'), node('搜索用户和微博'), field, node(desc='搜索用户和微博'), *extra)

        search_button = (f'<node package="{PACKAGE}" clickable="true" enabled="true" '
                         'bounds="[900,132][1080,258]">'
                         + node(desc='搜索', bounds='[954,170][990,208]') + '</node>')
        home = tree(node('全部关注 ▾'), search_button)
        empty = search_state()
        focused = search_state('', True)
        typed = search_state('repostfixture', True, node('搜索当前关键词'))
        result = search_state('repostfixture', False, node('重复视频验收 repostfixture'))
        j = Journey(Mock(), None)
        states = [home, empty, empty, focused, typed, typed, result]
        with patch('verify_ui_journeys.active_ui', side_effect=states), \
                patch.object(j, 'require_fixture_foreground'):
            self.assertEqual(result, search_fixture(j, 'repostfixture', '重复视频验收 repostfixture'))
        self.assertEqual([call('input', 'tap', '990', '195'), call('input', 'tap', '577', '344'),
                          call('input', 'text', 'repostfixture'), call('input', 'tap', '30', '40')],
                         j.adb.shell.call_args_list)
        self.assertEqual(["search-home-before", "search-tap", "search-route-confirmed", "tap",
                          "search-result-confirmed"], [event["event"] for event in j.navigation])

    def test_search_rejects_more_sheet_before_any_input(self):
        # Even if a transition exports the underlying home labels, the modal
        # must not be treated as an unobstructed home.
        xml = tree(node('全部关注 ▾'), node(desc='搜索'), node(desc='Close sheet'), node('复制正文'))
        j = Journey(Mock(), None)
        with patch('verify_ui_journeys.active_ui', return_value=xml), \
                patch('verify_ui_journeys.time.monotonic', side_effect=[0, 13]):
            with self.assertRaisesRegex(HarnessError, 'missing expected state'):
                search_fixture(j, 'portraitfixture', '竖图验收 portraitfixture')
        j.adb.shell.assert_not_called()
        self.assertEqual('portraitfixture', j.navigation[0]['query'])
        self.assertTrue(j.navigation[-1]['more_sheet_visible'])
        self.assertEqual(1, j.navigation[-1]['absent_counts']['Close sheet'])

    def test_launch_does_not_confirm_home_behind_more_sheet(self):
        xml = tree(node('全部关注 ▾'), node('微博'), node(desc='搜索'),
                   node(desc='Close sheet'), node('复制正文'))
        j = Journey(Mock(), None)
        with patch('verify_ui_journeys.logcat_start', return_value='123.123456789'), \
                patch('verify_ui_journeys.launch'), \
                patch('verify_ui_journeys.await_fixture_ready', return_value=123), \
                patch('verify_ui_journeys.active_ui', return_value=xml), \
                patch('verify_ui_journeys.time.monotonic', side_effect=[0, 13]):
            with self.assertRaisesRegex(HarnessError, 'missing expected state'):
                j.start(isolated_loopback=True)
        self.assertIsNone(j.fixture_pid)
        self.assertTrue(j.navigation[-1]['more_sheet_visible'])

    def test_search_refuses_disabled_or_obscured_target(self):
        button = (f'<node package="{PACKAGE}" clickable="true" enabled="true" '
                  'content-desc="搜索" bounds="[954,132][1080,258]"/>')
        overlay = (f'<node package="{PACKAGE}" clickable="true" enabled="true" '
                   'content-desc="更多" bounds="[900,132][1080,258]"/>')
        for xml in (tree(node('全部关注 ▾'), button.replace('enabled="true"', 'enabled="false"')),
                    tree(node('全部关注 ▾'), button, overlay),
                    tree(node('全部关注 ▾'), button, button)):
            with self.subTest(xml=xml):
                j = Journey(Mock(), None)
                with patch('verify_ui_journeys.active_ui', return_value=xml):
                    with self.assertRaises(HarnessError):
                        search_fixture(j, 'portraitfixture', '竖图验收 portraitfixture')
                j.adb.shell.assert_not_called()

    def test_search_ignores_feed_button_clipped_by_its_ancestors(self):
        search = (f'<node package="{PACKAGE}" clickable="true" enabled="true" '
                  'content-desc="搜索" bounds="[949,132][1075,258]"/>')
        more = (f'<node package="{PACKAGE}" clickable="true" enabled="true" '
                'content-desc="更多" bounds="[890,195][1016,285]"/>')
        feed = (f'<node package="{PACKAGE}" scrollable="true" bounds="[0,258][1080,2274]">'
                + more + '</node>')
        self.assertEqual((1012, 195), clickable_point(tree(search, feed), '搜索'))
        with self.assertRaisesRegex(HarnessError, 'obscured'):
            clickable_point(tree(search, feed.replace('[0,258]', '[0,132]')), '搜索')

    def test_video_pauses_with_one_surface_tap_only_when_controls_are_hidden(self):
        hidden = tree(f'<node package="{PACKAGE}" clickable="true" enabled="true" bounds="[0,0][1080,2400]"/>')
        playing = tree(f'<node package="{PACKAGE}" clickable="true" enabled="true" '
                       'content-desc="暂停" bounds="[50,2200][176,2326]"/>')
        for initial, expected in ((hidden, [call('input', 'tap', '540', '1200')]), (playing, [])):
            with self.subTest(initial=initial):
                j = Mock()
                j.wait.return_value = playing
                with patch('verify_ui_journeys.active_ui', return_value=initial):
                    tap_video_control(j, '暂停')
                self.assertEqual(expected + [call('input', 'tap', '113', '2263')], j.adb.shell.call_args_list)

    def test_account_entry_checks_offline_shell_and_both_return_paths(self):
        opening = '还没有账号，可添加一个账号开始使用。'
        account = tree(node('账号管理'), node(opening),
                       f'<node package="{PACKAGE}" text="添加账号" clickable="true" enabled="true" '
                       'bounds="[10,100][50,140]"/>')
        domain = '登录入口 · passport.weibo.com'
        error = '无法打开微博登录页，请检查网络后重试。'
        shell = tree(node('微博官方页面'), node(domain), node(error),
                     f'<node package="{PACKAGE}" text="重试" clickable="true" enabled="true" bounds="[10,200][50,240]"/>',
                     f'<node package="{PACKAGE}" content-desc="关闭微博登录" clickable="true" enabled="true" '
                     'bounds="[100,20][140,60]"/>')
        with TemporaryDirectory() as tmp:
            j = Journey(Mock(), Path(tmp))
            j.fixture_pid = 123
            states = [account, shell, account, shell, account]
            with patch('verify_ui_journeys.drawer_page'), patch('verify_ui_journeys.scroll_to_clickable'), \
                    patch.object(j, 'require_fixture_foreground'), \
                    patch.object(j, 'check', side_effect=[states[i] for i in (0, 1, 2, 4)]) as check, \
                    patch('verify_ui_journeys.active_ui', return_value=states[3]):
                account_entry(j)
            self.assertIn(domain, check.call_args_list[1].args)
            self.assertIn(error, check.call_args_list[1].args)
            self.assertIn('重试', check.call_args_list[1].args)
            self.assertEqual('account-close-return', check.call_args_list[2].args[0])
            self.assertEqual('account-empty-return', check.call_args_list[3].args[0])
            self.assertEqual([call('input', 'tap', '30', '120'), call('input', 'tap', '120', '40'),
                              call('input', 'tap', '30', '120'), call('input', 'keyevent', 'KEYCODE_BACK')],
                             j.adb.shell.call_args_list)

    def test_search_records_wrong_route_after_valid_home_tap(self):
        home = tree(node('全部关注 ▾'),
                    f'<node package="{PACKAGE}" clickable="true" enabled="true" '
                    'content-desc="搜索" bounds="[954,132][1080,258]"/>')
        sheet = tree(node(desc='Close sheet'), node('内容与分享'), node('复制正文'))
        j = Journey(Mock(), None)
        with patch('verify_ui_journeys.active_ui', side_effect=[home, sheet]), \
                patch.object(j, 'require_fixture_foreground'), \
                patch('verify_ui_journeys.time.monotonic', side_effect=[0, 0, 13]):
            with self.assertRaisesRegex(HarnessError, '返回, 搜索用户和微博'):
                search_fixture(j, 'giffixture', '动图验收 giffixture')
        j.adb.shell.assert_called_once_with('input', 'tap', '1017', '195')
        self.assertEqual(["search-home-before", "search-tap", "wait-timeout"],
                         [event['event'] for event in j.navigation])
        self.assertEqual([1017, 195], j.navigation[1]['point'])
        self.assertTrue(j.navigation[-1]['more_sheet_visible'])

    def test_immersive_prompt_dismisses_only_known_system_intro(self):
        xml = tree('<node package="android" resource-id="android:id/immersive_cling_title" '
                   'text="Viewing full screen" bounds="[0,0][100,50]"/>',
                   '<node package="android" resource-id="android:id/ok" '
                   'text="Got it" bounds="[100,200][200,300]"/>')
        j = Journey(Mock(), None)
        with patch('verify_ui_journeys.dump_ui', return_value=xml):
            dismiss_immersive_prompt(j)
        j.adb.shell.assert_called_once_with('input', 'tap', '150', '250')
        self.assertEqual('android-immersive-introduction-dismissed', j.steps[0]['checkpoint'])

    def test_fixture_launch_requires_scoped_ready_marker(self):
        adb = Mock()
        adb.text.return_value = 'D/WeiboFixture( 123): fixture_ready\n'
        with patch('verify_ui_journeys.app_pids', return_value={123}):
            self.assertEqual(123, await_fixture_ready(adb, '123.123456789'))
        self.assertIn('--pid=123', adb.text.call_args.args)
        self.assertIn('123.123456789', adb.text.call_args.args)
        adb.text.return_value = 'D/WeiboFixture( 123): timeline_refresh\n'
        with patch('verify_ui_journeys.app_pids', return_value={123}), \
                patch('verify_ui_journeys.time.monotonic', side_effect=[0, 1, 13]), \
                patch('verify_ui_journeys.time.sleep'):
            with self.assertRaisesRegex(HarnessError, 'fixture readiness was not confirmed'):
                await_fixture_ready(adb, '123.123456789')

class Dm404EvidenceTest(unittest.TestCase):
    def test_scoped_exact_diagnostic(self):
        marker = "D/WeiboFixture(  42): fixture_ready"
        exact = "D/WeiboRead(  42): message_read stage=Http status=404"
        foreign = "D/WeiboRead(  43): message_read stage=Http status=404"
        cases = {
            "one_target_pid_crlf": (marker + "\r\n" + exact + "\r\n", True),
            "zero_target_pid": (marker + "\n", False),
            "duplicate_target_pid": ("\n".join((marker, exact, exact)), False),
            "other_pid_only": ("\n".join((marker, foreign)), False),
            "other_pid_ignored_when_target_exact": ("\n".join((marker, foreign, exact)), True),
            "before_readiness": ("\n".join((exact, marker)), False),
            "unexpected_payload": ("\n".join((marker, exact + " synthetic-extra")), False),
        }
        for name, (sample, expected) in cases.items():
            with self.subTest(name=name):
                self.assertEqual(expected, matches_dm_404_diagnostic(sample, 42))

    def test_installed_apk_must_match_reference_bytes(self):
        with TemporaryDirectory() as folder:
            apk = Path(folder) / "reference.apk"
            apk.write_bytes(b"synthetic APK")
            digest = hashlib.sha256(apk.read_bytes()).hexdigest()
            adb = Mock()
            remote = "/data/app/~~abcd/com.weiboreopen.app-xyz==/base.apk"
            adb.shell.side_effect = ["10\r\n", f"package:{remote}\r\n", f"{digest}  {remote}\r\n"]
            self.assertEqual(digest, installed_apk_identity(adb, apk))
            self.assertEqual([call("am", "get-current-user"), call("pm", "path", "--user", "10", PACKAGE),
                              call("sha256sum", remote)], adb.shell.call_args_list)
            adb.shell.side_effect = ["10", f"package:{remote}", f"{'0' * 64}  {remote}"]
            with self.assertRaisesRegex(HarnessError, "does not match reference"):
                installed_apk_identity(adb, apk)
            adb.reset_mock()
            adb.shell.side_effect = ["10", ""]
            with self.assertRaisesRegex(HarnessError, "cannot identify"):
                installed_apk_identity(adb, apk)
            self.assertEqual([call("am", "get-current-user"), call("pm", "path", "--user", "10", PACKAGE)],
                             adb.shell.call_args_list)

    def test_installed_apk_falls_back_when_current_user_lookup_is_unavailable(self):
        with TemporaryDirectory() as folder:
            apk = Path(folder) / "reference.apk"
            apk.write_bytes(b"synthetic APK")
            digest = hashlib.sha256(apk.read_bytes()).hexdigest()
            remote = "/data/app/synthetic/base.apk"
            for unsupported in ("Unknown command: get-current-user", HarnessError("ADB shell am get-current-user failed")):
                with self.subTest(unsupported=unsupported):
                    adb = Mock()
                    adb.shell.side_effect = [unsupported, f"package:{remote}", f"{digest}  {remote}"]
                    self.assertEqual(digest, installed_apk_identity(adb, apk))
                    self.assertEqual([call("am", "get-current-user"), call("pm", "path", PACKAGE),
                                      call("sha256sum", remote)], adb.shell.call_args_list)



class ReportTest(unittest.TestCase):
    def test_failed_journey_keeps_xml_screenshot_and_log_signals(self):
        adb = Mock()
        adb.text.return_value = 'weibo_api35\nOK'
        logs = {'crash_signals': 1, 'anr_signals': 0, 'credential_matches': {}}
        with TemporaryDirectory() as tmp, \
                patch('verify_ui_journeys.Journey.start', autospec=True,
                      side_effect=lambda j, **_: setattr(j, 'fixture_pid', 123)), \
                patch('verify_ui_journeys.require_app_foreground'), \
                patch('verify_ui_journeys.logcat_start', return_value='123.123456789'), \
                patch('verify_ui_journeys.app_pids', return_value={123}), \
                patch('verify_ui_journeys.collect_app_logs', return_value=logs) as collect, \
                patch('verify_ui_journeys.screenshot', return_value=b'fixture-png'), \
                patch('verify_ui_journeys.dump_ui', return_value=tree(node('fixture'))), \
                patch.dict('verify_ui_journeys.SCENARIOS', {'drawer': Mock(side_effect=HarnessError('missing state'))}):
            output = Path(tmp)
            self.assertEqual(1, run(adb, output, ['drawer']))
            case = json.loads((output / 'journeys.json').read_text(encoding='utf-8'))['scenarios'][0]
            self.assertFalse(case['passed'])
            self.assertEqual('missing state', case['error'])
            self.assertEqual(logs, case['logs'])
            self.assertEqual(tree(node('fixture')), (output / 'drawer' / case['failure_xml']).read_bytes())
            self.assertEqual(b'fixture-png', (output / 'drawer' / case['failure_screenshot']).read_bytes())
            collect.assert_called_once_with(adb, '123.123456789', {123})

    def test_launch_failure_does_not_capture_real_account_foreground(self):
        adb = Mock()
        adb.text.return_value = 'weibo_api35\nOK'
        logs = {'crash_signals': 0, 'anr_signals': 0, 'credential_matches': {}}
        with TemporaryDirectory() as tmp, \
                patch('verify_ui_journeys.logcat_start', return_value='123.123456789'), \
                patch('verify_ui_journeys.launch', side_effect=HarnessError('launch failed')), \
                patch('verify_ui_journeys.collect_app_logs', return_value=logs), \
                patch('verify_ui_journeys.screenshot') as capture_png, \
                patch('verify_ui_journeys.dump_ui') as capture_xml:
            output = Path(tmp)
            self.assertEqual(1, run(adb, output, ['drawer']))
            case = json.loads((output / 'journeys.json').read_text(encoding='utf-8'))['scenarios'][0]
            self.assertFalse(case['passed'])
            self.assertEqual('launch failed', case['error'])
            self.assertEqual('no confirmed fixture launch', case['failure_visuals_skipped'])
            self.assertEqual(logs, case['logs'])
            capture_png.assert_not_called()
            capture_xml.assert_not_called()

    def test_foreground_change_does_not_capture_other_app(self):
        adb = Mock()
        adb.text.return_value = 'weibo_api35\nOK'
        adb.shell.return_value = 'mCurrentFocus=Window{abc u0 com.android.launcher3/.Launcher}'
        logs = {'crash_signals': 0, 'anr_signals': 0, 'credential_matches': {}}
        with TemporaryDirectory() as tmp, \
                patch('verify_ui_journeys.Journey.start', autospec=True,
                      side_effect=lambda j, **_: setattr(j, 'fixture_pid', 123)), \
                patch('verify_ui_journeys.logcat_start', return_value='123.123456789'), \
                patch('verify_ui_journeys.app_pids', return_value={123}), \
                patch('verify_ui_journeys.collect_app_logs', return_value=logs), \
                patch('verify_ui_journeys.screenshot') as capture_png, \
                patch('verify_ui_journeys.dump_ui') as capture_xml, \
                patch.dict('verify_ui_journeys.SCENARIOS', {'drawer': Mock(side_effect=HarnessError('missing state'))}):
            output = Path(tmp)
            self.assertEqual(1, run(adb, output, ['drawer']))
            case = json.loads((output / 'journeys.json').read_text(encoding='utf-8'))['scenarios'][0]
            self.assertEqual('app is not the focused window', case['failure_visuals_skipped'])
            capture_png.assert_not_called()
            capture_xml.assert_not_called()


class MediaSaveEvidenceTest(unittest.TestCase):
    def test_viewer_popup_requires_matching_window_package_and_fixture_pid(self):
        adb = Mock()
        dump = ('mCurrentFocus=Window{abc u0 Pop-Up Window}\n'
                '  Window #8 Window{abc u0 Pop-Up Window}:\n'
                '    mDisplayId=0 mSession=Session{aa 123:u0a123}\n'
                f'    mOwnerUid=10123 package={PACKAGE} appop=NONE\n')
        adb.shell.return_value = dump
        require_app_foreground(adb, 123)
        for changed in (dump.replace('123:u', '456:u'), dump.replace(PACKAGE, PACKAGE + '.other'),
                        dump.replace('#8 Window{abc', '#8 Window{def')):
            adb.shell.return_value = changed
            with self.assertRaises(HarnessError):
                require_app_foreground(adb, 123)

    def test_existing_row_is_rejected_before_tap(self):
        j = Mock()
        j.steps = []
        j.adb.shell.return_value = 'Row: 0 _id=42, is_pending=0\n'
        with self.assertRaisesRegex(HarnessError, 'already exists before save'):
            save_quality_image(j, '10', 'WeiboJourney-old', 'quality-preview.jpg', (120, 240), '保存图片')
        j.tap.assert_not_called()

    def test_no_op_save_cannot_pass(self):
        j = Mock()
        j.steps = []
        j.adb.shell.return_value = 'No result found.\n'
        with patch('verify_ui_journeys.time.monotonic', side_effect=[0, 1, 13]), \
                patch('verify_ui_journeys.time.sleep'):
            with self.assertRaisesRegex(HarnessError, 'not published after save'):
                save_quality_image(j, '10', 'WeiboJourney-new', 'quality-preview.jpg', (120, 240), '保存图片')
        j.tap.assert_called_once_with('保存图片')
        self.assertEqual(['quality-absent-before-save'], [step['checkpoint'] for step in j.steps])

    def test_new_published_jpeg_has_expected_dimensions_and_album_scope(self):
        j = Mock()
        j.steps = []
        j.adb.shell.side_effect = ['No result found.\n', 'Row: 0 _id=42, is_pending=1\n',
                                   'Row: 0 _id=42, is_pending=0\n']
        fixture = Path(__file__).resolve().parents[1] / 'fixtures/sanitized/media/quality-preview.jpg'
        j.adb.read_bytes.return_value = fixture.read_bytes()
        with patch('verify_ui_journeys.time.sleep'):
            save_quality_image(j, '10', 'WeiboJourney-new', 'quality-preview.jpg', (120, 240), '保存图片')
        self.assertEqual(['quality-absent-before-save', 'saved-quality'], [step['checkpoint'] for step in j.steps])
        self.assertEqual([120, 240], j.steps[-1]['dimensions'])
        for call in j.adb.shell.call_args_list:
            self.assertIn('Pictures/WeiboJourney-new/', call.args[-1])
            self.assertEqual(('--user', '10'), call.args[2:4])
        j.adb.read_bytes.assert_called_once_with(
            'exec-out', 'content', 'read', '--user', '10', '--uri', 'content://media/external/images/media/42')
        j.tap.assert_called_once_with('保存图片')

    def test_cleanup_uses_the_same_user_and_exact_run_album_and_file(self):
        j = Mock()
        j.adb.shell.side_effect = ['Row: 0 _id=42, is_pending=1\n', '', 'No result found.\n']
        cleanup_quality_images(j, '10', 'WeiboJourney-new', ['quality-preview.jpg'])
        queries_and_delete = j.adb.shell.call_args_list
        self.assertEqual(['query', 'delete', 'query'], [entry.args[1] for entry in queries_and_delete])
        for entry in queries_and_delete:
            self.assertEqual(('--user', '10'), entry.args[2:4])
            self.assertRegex(entry.args[-1], r"quality-preview_[a-f0-9]{8}\.jpg")
            self.assertIn('Pictures/WeiboJourney-new/', entry.args[-1])


class ImageRequestTrialEvidenceTest(unittest.TestCase):
    def trace(self, body_start=80, asset='body-preview', avatar=False):
        events = [
            'phase=feed scrolling=false target=false ns=10',
            'phase=touch action=down ns=20',
            'phase=feed scrolling=true target=true ns=30',
            'phase=touch action=up ns=50',
            'phase=feed scrolling=false target=true ns=70',
        ]
        if avatar:
            events.extend([
                'phase=client_start asset=avatar seq=1 ns=31',
                'phase=server_receive asset=avatar seq=2 ns=32',
            ])
        seq = 3 if avatar else 1
        events.extend([
            f'phase=client_start asset={asset} seq={seq} ns={body_start}',
            f'phase=server_receive asset={asset} seq={seq + 1} ns={body_start + 1}',
        ])
        return [f'image_trial {event}' for event in events]

    def test_accepts_idle_preview_and_immediate_original_with_avatar(self):
        self.assertEqual(80, check_image_request_trial(self.trace(), False, 'preview', True)['body_start_ns'])
        immediate = self.trace(body_start=40, asset='body-original', avatar=True)
        self.assertEqual(50, check_image_request_trial(immediate, True, 'original', False)['release_ns'])

    def test_accepts_lead_in_gesture_that_never_reached_target(self):
        events = self.trace()
        events[1:1] = [
            'image_trial phase=touch action=down ns=11',
            'image_trial phase=feed scrolling=true target=false ns=12',
            'image_trial phase=touch action=up ns=13',
            'image_trial phase=feed scrolling=false target=false ns=14',
        ]
        self.assertEqual(50, check_image_request_trial(events, False, 'preview', True)['release_ns'])

    def test_rejects_early_start_missing_receipt_mismatched_quality_and_warm_target(self):
        cases = [
            (self.trace(body_start=65), 'started before observed idle'),
            (self.trace()[:-1], 'expected one GET'),
            (self.trace(asset='body-original'), 'assets differ'),
            (self.trace(avatar=True), 'assets differ'),
            (self.trace()[1:], 'outside the idle viewport'),
            (self.trace(body_start=19), 'before the measured drag'),
            (self.trace()[:1] + self.trace()[2:], 'balanced timeline touch'),
            (self.trace()[:1] + ['image_trial phase=feed scrolling=true target=true ns=12'] + self.trace()[1:],
             'already visible'),
        ]
        for events, reason in cases:
            with self.subTest(reason=reason), self.assertRaisesRegex(ValueError, reason):
                check_image_request_trial(events, False, 'preview', True)


if __name__ == '__main__':
    unittest.main()
