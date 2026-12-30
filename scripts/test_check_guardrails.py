import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import check_guardrails
import check_protected_surface


class ProtectedSurfaceTest(unittest.TestCase):
    def test_audit_groups_and_ignores_unrelated_paths(self):
        paths = ['core/src/test/FooPropertyTest.kt', 'app/src/test/FooContractTest.kt',
                 'scripts/test_verify_emulator_matrix.py', 'build.gradle.kts', 'app/build.gradle.kts']
        with patch('builtins.print') as output:
            self.assertEqual(0, check_protected_surface.main(paths))
        report = str(output.call_args_list)
        for path in paths[:-1]:
            self.assertIn(path, report)
        self.assertNotIn(paths[-1], report)
        self.assertIn('assertions', report)


class PaletteGuardrailTest(unittest.TestCase):
    def test_palette_identity_is_not_appearance(self):
        path = Path('app/src/main/Screen.kt')
        bad = list(check_guardrails.kotlin_errors(path, 'val dark = colors == WeiboColors.Dark'))
        self.assertTrue(any('current.isDark' in message for _, message in bad))
        good = list(check_guardrails.kotlin_errors(path, 'val dark = colors.isDark'))
        self.assertEqual([], good)
        self.assertEqual([], list(check_guardrails.kotlin_errors(Path('WeiboDesignTokens.kt'), 'val base = WeiboColors.Dark')))

    def test_outlined_buttons_are_blocked_in_v2(self):
        path = Path('app/src/main/Screen.kt')
        bad_variant = list(check_guardrails.kotlin_errors(path, 'WeiboButton("重试", onRetry, variant = WeiboButtonVariant.Outline)'))
        self.assertTrue(any('Tonal/Primary/Ghost' in message for _, message in bad_variant))
        bad_m3 = list(check_guardrails.kotlin_errors(path, 'OutlinedButton(onClick = {}) { Text("x") }'))
        self.assertTrue(any('Tonal/Primary/Ghost' in message for _, message in bad_m3))
        good = list(check_guardrails.kotlin_errors(path, 'WeiboButton("重试", onRetry, variant = WeiboButtonVariant.Tonal)'))
        self.assertEqual([], good)

    def test_legacy_radio_and_raw_dropdown_are_blocked_in_v2(self):
        path = Path('app/src/main/Screen.kt')
        bad_radio = list(check_guardrails.kotlin_errors(path, 'RadioButton(selected = true, onClick = null)'))
        self.assertTrue(any('RadioButton is banned' in message for _, message in bad_radio))
        bad_menu = list(check_guardrails.kotlin_errors(path, 'DropdownMenu(expanded = true, onDismissRequest = {}) {}'))
        self.assertTrue(any('WeiboDropdownMenu' in message for _, message in bad_menu))
        good_menu = list(check_guardrails.kotlin_errors(path, 'WeiboDropdownMenu(expanded = true, onDismissRequest = {}) {}'))
        self.assertEqual([], good_menu)
        allowed_viewer = list(
            check_guardrails.kotlin_errors(
                Path('app/src/main/MultiVideoPlayerOverlay.kt'),
                'DropdownMenu(expanded = true, onDismissRequest = {}) {}',
            )
        )
        self.assertEqual([], allowed_viewer)

    def test_generic_json_in_composable(self):
        path = Path('Screen.kt')
        for model in ('Model', 'List<Model>', 'Map<String, List<Model>>'):
            call = f'Json.decodeFromString<{model}>(raw)'
            self.assertEqual([], list(check_guardrails.kotlin_errors(path, 'fun parse() = ' + call)))
            errors = list(check_guardrails.kotlin_errors(path, '@Composable fun View() = ' + call))
            self.assertEqual([(1, 'parse data before entering @Composable')], errors)

    def test_extension_items_require_both_arguments(self):
        for receiver in ('LazyListScope', 'androidx.compose.foundation.lazy.LazyListScope'):
            for method in ('items', 'itemsIndexed'):
                for args in ('key = { it }', 'contentType = { "row" }', 'key = { it }, contentType = { "row" }'):
                    sample = f'fun {receiver}.rows() {{ {method}(data, {args}) {{}} }}'
                    errors = list(check_guardrails.kotlin_errors(Path('Screen.kt'), sample))
                    if ',' in args:
                        self.assertEqual([], errors)
                    else:
                        self.assertEqual([(1, 'LazyColumn items require explicit key and contentType')], errors)

    def test_overloaded_extensions_and_branch_join(self):
        source = """
            fun LazyListScope.rows(data: List<Row>) = items(data) {}
            fun LazyListScope.rows() {
                if (ok) { items(data, key = key, contentType = type) {} }
                else { item(key = "empty") {} }
                item(key = "feedback") {}
            }
        """
        errors = list(check_guardrails.kotlin_errors(Path('Screen.kt'), source))
        self.assertEqual([2, 6], [line for line, _ in errors])
        self.assertIn('key and contentType', errors[0][1])
        self.assertIn('trailingFooterItem', errors[1][1])

    def test_extension_footer_after_rows(self):
        rows = 'items(rows, key = { it }, contentType = { "row" }) {}'
        helpers = """
            fun LazyListScope.header() { item(key = "title") {} }
            fun LazyListScope.cards() { ROWS }
            fun LazyListScope.feedback() {
                when { loading -> item(key = "loading") {}
                       else -> { if (failed) { item(key = "error") {} } } }
            }
        """.replace('ROWS', rows)
        for body in (rows, 'cards()'):
            sample = 'LazyColumn { header(); if (show) { ' + body + '; feedback() } }' + helpers
            errors = list(check_guardrails.kotlin_errors(Path('Screen.kt'), sample))
            self.assertEqual([5, 6], [line for line, _ in errors])
            self.assertTrue(all('trailingFooterItem' in message for _, message in errors))
            good = sample.replace('item(key = "loading")', 'trailingFooterItem("loading", empty)')
            good = good.replace('item(key = "error")', 'item(key = "error-$empty")')
            self.assertEqual([], list(check_guardrails.kotlin_errors(Path('Screen.kt'), good)))

    def test_mutually_exclusive_rows_are_not_footers(self):
        helpers = """
            fun LazyListScope.cards() { items(rows, key = key, contentType = type) {} }
            fun LazyListScope.other() { item(key = "header") {} }
        """
        for body in ('if (ok) { cards() } else { other() }',
                     'when { ok -> { cards() } else -> item(key = "empty") {} }'):
            sample = helpers + 'fun LazyListScope.content() { ' + body + ' }'
            self.assertEqual([], list(check_guardrails.kotlin_errors(Path('Screen.kt'), sample)))

    def test_extension_conditional_static_footer(self):
        sample = """
            fun LazyListScope.cards() {
                itemsIndexed(rows, key = key, contentType = type) {}
                if (failed) { item(key = "error") {} }
            }
        """
        errors = list(check_guardrails.kotlin_errors(Path('Screen.kt'), sample))
        self.assertEqual(1, len(errors))
        self.assertIn('trailingFooterItem', errors[0][1])

    def test_static_trailing_lazy_footer_key_is_blocked(self):
        path = Path('app/src/main/Screen.kt')
        bad_direct = """
            LazyColumn {
                items(rows, key = { it.id }, contentType = { "row" }) {}
                item(key = "feedback", contentType = "feedback") {}
            }
        """
        bad_branch_items = """
            LazyColumn {
                if (comments) {
                    items(rows, key = { it.id }, contentType = { "row" }) {}
                }
                item(key = "feedback", contentType = "feedback") {}
            }
        """
        bad_extension = """
            private fun LazyListScope.tabItems(rows: List<String>) {
                items(rows, key = { it }, contentType = { "row" }) {}
                item(key = "footer", contentType = "footer") {}
            }
        """
        for sample in (bad_direct, bad_branch_items, bad_extension):
            errors = list(check_guardrails.kotlin_errors(path, sample))
            self.assertTrue(
                any('trailingFooterItem' in message for _, message in errors),
                f'expected guardrail error for:\n{sample}',
            )
        good_helper = """
            LazyColumn {
                items(rows, key = { it.id }, contentType = { "row" }) {}
                trailingFooterItem("feedback", empty = rows.isEmpty()) {}
            }
        """
        good_dynamic = """
            LazyColumn {
                items(rows, key = { it.id }, contentType = { "row" }) {}
                item(key = if (rows.isEmpty()) "initial" else "feedback", contentType = "feedback") {}
            }
        """
        good_conditional_more = """
            LazyColumn {
                item(key = "header", contentType = "header") {}
                items(rows, key = { it.id }, contentType = { "row" }) {}
                if (hasMore) {
                    item(key = "more", contentType = "more") {}
                }
            }
        """
        for sample in (good_helper, good_dynamic, good_conditional_more):
            self.assertEqual([], list(check_guardrails.kotlin_errors(path, sample)))

    def test_invalid_weibo_friendship_routes_are_blocked(self):
        path = Path('core/src/main/AjaxEndpoints.kt')
        for bad in (
            'transport.jsonPost("friendships/destroy", "uid" to uid)',
            'val route = "/ajax/friendships/destroy"',
            'transport.jsonPost("friendships/special", "uid" to uid)',
            'val route = "/ajax/friendships/special"',
        ):
            errors = list(check_guardrails.kotlin_errors(path, bad))
            self.assertTrue(
                any('friendships/destory' in message for _, message in errors),
                f'expected guardrail error for: {bad}',
            )
        for good in (
            'transport.jsonPost("friendships/create", "friend_uid" to uid)',
            'transport.jsonPost("friendships/destory", "uid" to uid)',
            'transport.jsonPost("friendships/specialAdd", "touid" to uid)',
            'transport.jsonPost("friendships/specialDestory", "touid" to uid)',
        ):
            self.assertEqual([], list(check_guardrails.kotlin_errors(path, good)))

    def test_invalid_weibo_group_and_block_routes_are_blocked(self):
        path = Path('core/src/main/SocialEndpoints.kt')
        for bad in (
            'transport.jsonPost("friendships/groups/create", "name" to name)',
            'transport.jsonPost("friendships/groups/update", "list_id" to id)',
            'transport.jsonPost("friendships/groups/destroy", "list_id" to id)',
            'val route = "/ajax/friendships/groups/members/add"',
            'val route = "/ajax/friendships/groups/members/destroy"',
            'transport.jsonPost("blocks/create", "uid" to uid)',
            'transport.jsonPost("blocks/destroy", "uid" to uid)',
            'transport.get("blocks/blocking", "page" to "1")',
        ):
            errors = list(check_guardrails.kotlin_errors(path, bad))
            self.assertTrue(
                any('profile/(createGroup' in message for _, message in errors),
                f'expected guardrail error for: {bad}',
            )
        for good in (
            'transport.jsonPost("profile/createGroup", "name" to name)',
            'transport.jsonPost("profile/updateGroup", "list_id" to id, "name" to name)',
            'transport.jsonPost("profile/destroyGroup", "list_id" to id)',
            'transport.jsonPost("profile/setGroup", "uids" to uid)',
            'transport.get("profile/getGroupList", "uid" to uid)',
            'transport.jsonPostPrimitives("statuses/filterUser", "uid" to JsonPrimitive(uid))',
            'transport.jsonPost("statuses/deleteFilters", "uid" to uid)',
            'transport.get("setting/getFilteredUsers", "page" to "1")',
        ):
            self.assertEqual([], list(check_guardrails.kotlin_errors(path, good)))

    def test_edit_history_requires_mid_and_page_not_id(self):
        path = Path('core/src/main/SocialEndpoints.kt')
        for bad in (
            'transport.get("statuses/editHistory", "id" to statusId)',
            'transport.get("statuses/editHistory", "mid" to statusId)',
            'transport.get("statuses/editHistory", "id" to statusId, "page" to "1")',
        ):
            errors = list(check_guardrails.kotlin_errors(path, bad))
            self.assertTrue(
                any('statuses/editHistory must send "mid" and "page"' in message for _, message in errors),
                f'expected guardrail error for: {bad}',
            )
        good = 'transport.get("statuses/editHistory", "mid" to statusId, "page" to page.toString())'
        self.assertEqual([], list(check_guardrails.kotlin_errors(path, good)))

    def test_search_html_parser_forbids_throwing_number_conversions(self):
        path = Path('core/src/main/SearchHtmlParser.kt')
        for bad in ('val secs = raw.toLong()', 'val hour = raw.toInt()'):
            errors = list(check_guardrails.kotlin_errors(path, bad))
            self.assertTrue(
                any('toLongOrNull()/toIntOrNull()' in message for _, message in errors),
                f'expected guardrail error for: {bad}',
            )
        good = 'val secs = raw.toLongOrNull() ?: return null; val hour = raw.toIntOrNull() ?: return null'
        self.assertEqual([], list(check_guardrails.kotlin_errors(path, good)))

    def test_draft_editor_forbids_truncated_share_uuid_key(self):
        path = Path('app/src/main/DraftEditor.kt')
        bad = 'val id = "share:${share.id.take(8)}"'
        errors = list(check_guardrails.kotlin_errors(path, bad))
        self.assertTrue(any('full shareId' in message for _, message in errors))
        good = 'val id = "share:${share.id}"'
        self.assertEqual([], list(check_guardrails.kotlin_errors(path, good)))


class CredentialScanTest(unittest.TestCase):
    def test_scan_skips_build_outputs_but_checks_source_tests_and_docs(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(['git', 'init', '-q', directory], check=True)
            project_inputs = ('app/src/main/Source.kt', 'app/src/test/SourceTest.kt', 'docs/guide.md')
            outputs = ('app/build/output.txt', 'app/generated/output.txt')
            for name in (*project_inputs, *outputs):
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text('XSRF-' + 'TOKEN' + '=' + 'synthetic_value', encoding='utf-8')
            subprocess.run(['git', 'add', '--', 'docs/guide.md', *outputs], cwd=root, check=True)
            with patch.object(check_guardrails, 'ROOT', root), patch('sys.stderr') as errors:
                self.assertEqual(1, check_guardrails.main())
            output = ''.join(call.args[0] for call in errors.write.call_args_list)
            for name in project_inputs:
                self.assertIn(f'{name}: possible raw credential', output)
                (root / name).write_text('sanitized fixture', encoding='utf-8')
            with patch.object(check_guardrails, 'ROOT', root), patch('builtins.print'):
                self.assertEqual(0, check_guardrails.main())

    def test_rejects_credentials_in_evidence_text(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(['git', 'init', '-q', directory], check=True)
            for suffix in ('txt', 'md', 'log'):
                (root / f'evidence.{suffix}').write_text('XSRF-' + 'TOKEN' + '=' + 'synthetic_value', encoding='utf-8')
            with patch.object(check_guardrails, 'ROOT', root), patch('sys.stderr') as errors:
                self.assertEqual(1, check_guardrails.main())
            output = ''.join(call.args[0] for call in errors.write.call_args_list)
            for suffix in ('txt', 'md', 'log'):
                self.assertIn(f'evidence.{suffix}: possible raw credential', output)
