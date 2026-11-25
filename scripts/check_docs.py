"""Check local Markdown references and examples; never builds Android."""
import json
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
for path in root.rglob('*.md'):
    if any(part in {'.git', 'node_modules', 'build', '.gradle'} for part in path.parts):
        continue
    content = path.read_text()
    assert len(re.findall(r'^```', content, re.M)) % 2 == 0, path
    for example in re.findall(r'^```json\n(.*?)^```', content, re.M | re.S):
        json.loads(example)
    for reference in re.findall(r'\]\(([^)]+)\)', content):
        if '://' in reference or reference.startswith('#'):
            continue
        assert (path.parent / reference.split('#')[0]).is_file(), (path, reference)
print('Documentation examples and local links OK')
