import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import check_guardrails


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
