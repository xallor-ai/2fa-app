import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('repository_policy', Path(__file__).resolve().parents[1]/'check-repository.py')
policy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(policy)


class RepositoryPolicyTest(unittest.TestCase):
    def fixture(self, root):
        (root/'settings.gradle.kts').write_text('include('+','.join('"'+m+'"' for m in policy.EDGES)+')', encoding='utf-8')
        for module, targets in policy.EDGES.items():
            directory = root/module.lstrip(':').replace(':', '/')
            directory.mkdir(parents=True)
            (directory/'build.gradle.kts').write_text('\n'.join('implementation(project("'+t+'"))' for t in targets), encoding='utf-8')

    def test_reviewed_graph_and_offline_uri_parsers_are_allowed(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); self.fixture(root)
            source = root/'core/import/src/main/kotlin/Parser.kt'; source.parent.mkdir(parents=True)
            source.write_text('import java.net.URI\nimport java.net.IDN', encoding='utf-8')
            issues, _ = policy.check_structure(root)
            self.assertEqual([], issues)

    def test_server_cannot_load_client_vault_and_cycle_is_reported(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); self.fixture(root)
            with (root/'server/build.gradle.kts').open('a') as f:
                f.write('\nimplementation(project(":core:vault"))')
            with (root/'core/model/build.gradle.kts').open('a') as f:
                f.write('\napi(project(":core:otp"))')
            issues, _ = policy.check_structure(root)
            self.assertTrue(any('server: forbidden' in i for i in issues))
            self.assertTrue(any('cycle' in i for i in issues))

    def test_network_and_android_rejected_but_test_fixture_is_not_production(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); self.fixture(root)
            for kind in ['main', 'test']:
                source = root/f'core/otp/src/{kind}/kotlin/Probe.kt'; source.parent.mkdir(parents=True)
                source.write_text('import okhttp3.OkHttpClient\nimport java.net.*\nimport android.content.Context', encoding='utf-8')
            issues, _ = policy.check_structure(root)
            self.assertEqual(3, len(issues))
            self.assertTrue(all('/main/' in i for i in issues))

    def test_dynamic_dependency_and_new_module_require_policy_review(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); self.fixture(root)
            with (root/'settings.gradle.kts').open('a') as f:
                f.write('\ninclude(":new-module")')
            with (root/'server/build.gradle.kts').open('a') as f:
                f.write('\nimplementation(project(variable))')
            issues, _ = policy.check_structure(root)
            self.assertTrue(any('Settings' in i for i in issues))
            self.assertTrue(any('syntax' in i for i in issues))

    def test_git_exclusion_and_force_added_runtime_are_both_checked(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            subprocess.run(['git', 'init', '-q', str(root)], check=True, capture_output=True)
            (root/'.gitignore').write_text('runtime/\n')
            (root/'source.kt').write_text('fixture')
            (root/'runtime').mkdir(); (root/'runtime/data.db').write_text('public fixture')
            source = {'.gitignore', 'source.kt'}
            self.assertEqual([], policy.check_git(root, source))
            subprocess.run(['git', 'add', '-f', 'runtime/data.db'], cwd=root, check=True, capture_output=True)
            self.assertIn('runtime/data.db', '\n'.join(policy.check_git(root, source)))
            (root/'.gitignore').write_text('runtime/\nsource.kt\n')
            self.assertIn('Source hidden from Git: source.kt', policy.check_git(root, source))

    def harmony_fixture(self, root):
        base = root/policy.HARMONY
        for name in policy.HARMONY_REQUIRED:
            (base/name).parent.mkdir(parents=True, exist_ok=True)
            (base/name).write_text('{}', encoding='utf-8')
        (base/'build-profile.json5').write_text('{ "app": { "signingConfigs": [], "products": [] } }', encoding='utf-8')
        (base/'core/src/main/ets').mkdir(parents=True, exist_ok=True)
        (base/'core/src/main/ets/ok.ts').write_text("import { x } from './util/bytes';\n// import { hilog } from '@kit.PerformanceAnalysisKit'", encoding='utf-8')

    def test_harmony_client_layout_is_accepted_and_absent_client_is_ignored(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            self.assertEqual([], policy.check_harmony(root))
            self.harmony_fixture(root)
            self.assertEqual([], policy.check_harmony(root))

    def test_harmony_core_must_stay_platform_free_and_unsigned(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder); self.harmony_fixture(root)
            base = root/policy.HARMONY
            for index, line in enumerate(["import { hilog } from '@kit.PerformanceAnalysisKit';", "import fs from '@ohos.file.fs';",
                                          "export { x } from '@system.router';", "import fs from 'node:fs';", "const m = require('@ohos.net.http');"]):
                (base/f'core/src/main/ets/bad{index}.ts').write_text(line, encoding='utf-8')
            (base/'entry/src/main/ets').mkdir(parents=True)
            (base/'entry/src/main/ets/Page.ets').write_text("import { hilog } from '@kit.PerformanceAnalysisKit';", encoding='utf-8')
            self.assertEqual(5, len([i for i in policy.check_harmony(root) if 'platform import' in i]))
            (base/'build-profile.json5').write_text('{ "app": { "signingConfigs": [ { "name": "x", "material": { "storePassword": "p" } } ] } }', encoding='utf-8')
            self.assertTrue(any('signing material' in i for i in policy.check_harmony(root)))
            (base/'core/Index.ets').unlink()
            self.assertTrue(any('missing core/Index.ets' in i for i in policy.check_harmony(root)))

if __name__ == '__main__': unittest.main()
