"""Check repository rules that Android Lint does not cover."""

from bisect import bisect_right
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GENERATED_DIRECTORIES = {'.git', '.gradle', '.kotlin', 'build', 'generated', '__pycache__'}
TOKEN = re.compile(
    r'/\*[\s\S]*?\*/|//[^\n]*|"""[\s\S]*?"""|"(?:\\.|[^"\\])*"'
    r"|'(?:\\.|[^'\\])*'|[A-Za-z_]\w*|[^\s]"
)
SENSITIVE_LOG = re.compile(r'cookie|xsrf|sub=|wbpsess|authorization', re.I)
CREDENTIAL = re.compile(
    r'\b(?:SUB=_2A[A-Za-z0-9_-]+|XSRF-TOKEN\s*=\s*[A-Za-z0-9%_-]+|'
    r'WBPSESS\s*=\s*[A-Za-z0-9%_-]+|Authorization\s*:\s*Bearer\s+\S+)',
    re.I,
)


def closing(tokens, start):
    pairs = {'(': ')', '{': '}', '[': ']'}
    stack = []
    for cursor in range(start, len(tokens)):
        token = tokens[cursor]
        if token in pairs:
            stack.append(pairs[token])
        elif stack and token == stack[-1]:
            stack.pop()
            if not stack:
                return cursor
    return len(tokens) - 1


def has_static_string_key(tokens, paren_start):
    cursor = paren_start + 1
    while cursor < len(tokens) and tokens[cursor] != ')':
        if tokens[cursor] in ('(', '{', '['):
            cursor = closing(tokens, cursor)
        elif tokens[cursor:cursor + 2] == ['key', '=']:
            value_start = cursor + 2
            value_end = value_start
            while value_end < len(tokens) and tokens[value_end] not in (',', ')'):
                if tokens[value_end] in ('(', '{', '['):
                    value_end = closing(tokens, value_end)
                value_end += 1
            value = tokens[value_start:value_end]
            return len(value) == 1 and value[0].startswith('"') and '$' not in value[0]
        cursor += 1
    return False


def block_contains_items(tokens, start, end):
    cursor = start + 1
    while cursor < end:
        token = tokens[cursor]
        if token == 'LazyColumn':
            cursor += 1
            if cursor < end and tokens[cursor] == '(':
                cursor = closing(tokens, cursor) + 1
            if cursor < end and tokens[cursor] == '{':
                cursor = closing(tokens, cursor) + 1
            continue
        if token in ('items', 'itemsIndexed') and tokens[cursor + 1:cursor + 2] == ['(']:
            return True
        cursor += 1
    return False


def trailing_static_footer_errors(tokens, matches, line_starts, block_start, block_end):
    seen_items = False
    cursor = block_start + 1
    while cursor < block_end:
        token = tokens[cursor]
        if token == 'LazyColumn':
            cursor += 1
            if cursor < block_end and tokens[cursor] == '(':
                cursor = closing(tokens, cursor) + 1
            if cursor < block_end and tokens[cursor] == '{':
                cursor = closing(tokens, cursor) + 1
            continue
        if token in ('items', 'itemsIndexed') and tokens[cursor + 1:cursor + 2] == ['(']:
            seen_items = True
            cursor = closing(tokens, cursor + 1) + 1
            if cursor < block_end and tokens[cursor] == '{':
                cursor = closing(tokens, cursor) + 1
            continue
        if token == 'item' and tokens[cursor + 1:cursor + 2] == ['(']:
            if seen_items and has_static_string_key(tokens, cursor + 1):
                line = bisect_right(line_starts, matches[cursor].start())
                yield (
                    line,
                    'static trailing LazyColumn item key can anchor scroll to bottom on async load; '
                    'use trailingFooterItem(baseKey, empty)',
                )
            cursor = closing(tokens, cursor + 1) + 1
            if cursor < block_end and tokens[cursor] == '{':
                cursor = closing(tokens, cursor) + 1
            continue
        if token == '{':
            end = closing(tokens, cursor)
            if not seen_items and block_contains_items(tokens, cursor, end):
                seen_items = True
            cursor = end + 1
            continue
        if token in ('(', '['):
            cursor = closing(tokens, cursor) + 1
            continue
        cursor += 1


def missing_item_arguments(tokens, start):
    names = set()
    cursor = start + 1
    while cursor < len(tokens) and tokens[cursor] != ')':
        if tokens[cursor] in ('(', '{', '['):
            cursor = closing(tokens, cursor)
        elif tokens[cursor:cursor + 2] in (['key', '='], ['contentType', '=']):
            names.add(tokens[cursor])
        cursor += 1
    return names != {'key', 'contentType'}


def kotlin_errors(path, source):
    line_starts = [0, *(match.end() for match in re.finditer(r'\n', source))]
    matches = [match for match in TOKEN.finditer(source) if not match[0].startswith(('//', '/*'))]
    tokens = [match[0] for match in matches]
    composable_until = -1
    awaiting_composable = False
    lazy_until = -1
    for index, token in enumerate(tokens):
        tail = tokens[index:index + 4]
        line = bisect_right(line_starts, matches[index].start())
        if tail[:2] == ['@', 'Composable']:
            awaiting_composable = True
        if awaiting_composable and token == 'fun':
            awaiting_composable = False
            start = index + 1
            while start < len(tokens) and tokens[start] not in ('{', '=', 'fun'):
                if tokens[start] == '(':
                    start = closing(tokens, start)
                start += 1
            if start < len(tokens) and tokens[start] == '{':
                composable_until = closing(tokens, start)
            elif start < len(tokens) and tokens[start] == '=':
                composable_until = start + 1
                while composable_until < len(tokens) and tokens[composable_until] not in ('fun', 'class', '@'):
                    if tokens[composable_until] in ('(', '{', '['):
                        composable_until = closing(tokens, composable_until)
                    composable_until += 1
        if index <= composable_until and (tail[:2] == ['Regex', '('] or tail == ['Json', '.', 'decodeFromString', '(']):
            yield line, 'parse data before entering @Composable'
        if tail == ['ExoPlayer', '.', 'Builder', '('] and path.name != 'SingleExoPlayerManager.kt':
            yield line, 'only the singleton manager may build an ExoPlayer'
        if len(tail) == 4 and tail[:2] == ['Log', '.'] and tail[3] == '(':
            if SENSITIVE_LOG.search(' '.join(tokens[index + 4:closing(tokens, index + 3)])):
                yield line, 'logging a sensitive identifier'
        if token == 'LazyColumn':
            cursor = index + 1
            if tokens[cursor:cursor + 1] == ['(']:
                cursor = closing(tokens, cursor) + 1
            if tokens[cursor:cursor + 1] == ['{']:
                lazy_until = closing(tokens, cursor)
                if path.name != 'LazyListFooter.kt' and 'test' not in path.parts:
                    yield from trailing_static_footer_errors(tokens, matches, line_starts, cursor, lazy_until)
        if tail[:3] == ['fun', 'LazyListScope', '.'] and path.name != 'LazyListFooter.kt' and 'test' not in path.parts:
            start = index + 3
            while start < len(tokens) and tokens[start] not in ('{', '=', 'fun'):
                if tokens[start] == '(':
                    start = closing(tokens, start)
                start += 1
            if start < len(tokens) and tokens[start] == '{':
                yield from trailing_static_footer_errors(
                    tokens, matches, line_starts, start, closing(tokens, start),
                )
        if index <= lazy_until and token in ('items', 'itemsIndexed') and tail[1:2] == ['(']:
            if missing_item_arguments(tokens, index + 1):
                yield line, 'LazyColumn items require explicit key and contentType'
        if (tail[:2] == ['WeiboColors', '.'] and tail[2:3] in (['Light'], ['Dark'])
                and path.name != 'WeiboDesignTokens.kt' and 'test' not in path.parts):
            yield line, 'use LocalWeiboColors.current.isDark for appearance, or WeiboPalette.colors for a palette'
        if '微博尾巴' in token or re.search(r'(?i)^(?:theme|color)?skins?$|theme(?:skin|preset)|weibotail', token):
            yield line, 'theme skins and post signatures are out of scope'
        if re.match(r'^"http://[^" ]*\.(?:sinaimg\.cn|weibocdn\.com|weibo\.com)[/"?]', token, re.I):
            yield line, 'use the media URL normalizer and HTTPS for Weibo media'
        if tail[:3] == ['WeiboButtonVariant', '.', 'Outline'] or tail[:2] == ['OutlinedButton', '(']:
            yield line, 'outlined buttons are banned in V2; use WeiboButton with Tonal/Primary/Ghost pill variant'
        if tail[:2] == ['RadioButton', '('] and 'test' not in path.parts:
            yield line, 'Material RadioButton is banned in V2; use tonal selectable row with accent Check icon'
        if (tail[:2] == ['DropdownMenu', '(']
                and path.name not in {'WeiboSurfacePrimitives.kt', 'FullScreenImageViewer.kt', 'MultiVideoPlayerOverlay.kt'}
                and 'test' not in path.parts):
            yield line, 'raw DropdownMenu is banned in V2; use WeiboDropdownMenu for consistent surface and radius'
        if re.match(r'^"(?:/ajax/)?friendships/(?:destroy|special)"$', token):
            yield (
                line,
                'invalid Weibo friendship route; use friendships/destory (uid) '
                'or friendships/specialAdd and friendships/specialDestory (touid)',
            )
        if re.match(
            r'^"(?:/ajax/)?(?:friendships/groups/(?:create|update|destroy|members/add|members/destroy)'
            r'|blocks/(?:create|destroy|blocking))"$',
            token,
        ):
            yield (
                line,
                'invalid Weibo group/block route; use profile/(createGroup|updateGroup|destroyGroup|setGroup|getGroupList) '
                'and statuses/(filterUser|deleteFilters) or setting/getFilteredUsers',
            )
        if tail[:3] == ['get', '(', '"statuses/editHistory"'] and 'test' not in path.parts:
            call_tokens = tokens[index + 2:closing(tokens, index + 1)]
            if '"id"' in call_tokens or '"mid"' not in call_tokens or '"page"' not in call_tokens:
                yield (
                    line,
                    'statuses/editHistory must send "mid" and "page" query parameters, not "id"',
                )
        if (
            path.name == 'SearchHtmlParser.kt'
            and 'test' not in path.parts
            and tail[:3] in (['.', 'toLong', '('], ['.', 'toInt', '('])
            and (index == 0 or tokens[index - 1] != ')')
        ):
            yield (
                line,
                'SearchHtmlParser must use toLongOrNull()/toIntOrNull() so untrusted HTML numbers never throw',
            )
        if (
            path.name == 'DraftEditor.kt'
            and 'test' not in path.parts
            and token.startswith('"share:')
            and '.take(' in token
        ):
            yield (
                line,
                'share draft key must use full shareId (never truncate UUID with .take(...))',
            )


def main():
    files = subprocess.check_output(
        ['git', 'ls-files', '-z', '--cached', '--others', '--exclude-standard'], cwd=ROOT,
    ).decode('utf-8').split('\0')
    errors = []
    for name in sorted(set(files) - {''}):
        path = ROOT / name
        if GENERATED_DIRECTORIES.intersection(Path(name).parts[:-1]) or not path.is_file():
            continue
        if path.suffix.lower() == '.so':
            errors.append(f'{name}: native binaries are prohibited')
        is_project_input = path.suffix.lower() in {'.kt', '.java', '.xml', '.json', '.jsonl', '.har', '.txt', '.md', '.log'}
        if not is_project_input:
            continue
        source = path.read_text(encoding='utf-8-sig')
        if CREDENTIAL.search(source):
            errors.append(f'{name}: possible raw credential')
        if path.suffix == '.kt':
            errors.extend(f'{name}:{line}: {reason}' for line, reason in kotlin_errors(path, source))
    if errors:
        print('\n'.join(errors), file=sys.stderr)
        return 1
    print('Guardrails passed')
    return 0


if __name__ == '__main__':
    sys.exit(main())
