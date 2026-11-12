"""Exercise the real pinned Gradle verifier/locker on an isolated local Maven fixture.

No app behavior, publisher authentication or remote CI acceptance is claimed.
No existing dependency cache artifact is edited. Fixtures and failed logs remain.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import time
import zipfile
import io

ROOT = Path(__file__).resolve().parents[1]


def main():
    if not __debug__:
        raise RuntimeError('Dependency proof requires Python without -O or PYTHONOPTIMIZE')
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output',required=True,type=Path)
    args=parser.parse_args();out=args.output.resolve();out.mkdir(parents=True,exist_ok=True)
    if any(out.iterdir()): raise ValueError('Use a new empty probe output directory')
    root=out/'fixture';root.mkdir();(root/'settings.gradle').write_text("rootProject.name='xallor-dependency-guard-probe'\n",encoding='utf-8')
    build="""plugins { id 'java' }
repositories { maven { url = uri('repo') } }
dependencies { implementation 'test.xallor.guard:library:VERSION' }
dependencyLocking { lockAllConfigurations(); lockMode = LockMode.STRICT }
tasks.register('verifyFixture') { doLast { configurations.compileClasspath.files.each { assert it.isFile() } } }
"""
    file=root/'build.gradle';file.write_text(build.replace('VERSION','1.0'),encoding='utf-8')
    golden={};entries=[]
    for version in ['1.0','2.0']:
        d=root/'repo/test/xallor/guard/library'/version;d.mkdir(parents=True)
        p=d/f'library-{version}.pom';p.write_text(f'<project><modelVersion>4.0.0</modelVersion><groupId>test.xallor.guard</groupId><artifactId>library</artifactId><version>{version}</version></project>',encoding='utf-8')
        jar=d/f'library-{version}.jar';buffer=io.BytesIO()
        with zipfile.ZipFile(buffer,'w') as z:z.writestr('public-fixture.txt','original-'+version)
        jar.write_bytes(buffer.getvalue());golden[version]=jar.read_bytes()
        artifacts=''.join(f'<artifact name="{f.name}"><sha256 value="{hashlib.sha256(f.read_bytes()).hexdigest()}"/></artifact>' for f in [p,jar])
        entries.append(f'<component group="test.xallor.guard" name="library" version="{version}">{artifacts}</component>')
    (root/'gradle').mkdir();meta=root/'gradle/verification-metadata.xml'
    meta.write_text('<verification-metadata xmlns="https://schema.gradle.org/dependency-verification"><configuration><verify-metadata>true</verify-metadata><verify-signatures>false</verify-signatures></configuration><components>'+''.join(entries)+'</components></verification-metadata>',encoding='utf-8')
    java=Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java')
    command=[str(java),'-classpath',str(ROOT/'gradle/wrapper/gradle-wrapper.jar'),'org.gradle.wrapper.GradleWrapperMain','--project-dir',str(root),'verifyFixture','--dependency-verification','strict','--offline','--no-build-cache','--no-configuration-cache','--no-daemon','--max-workers=1','--console=plain','-Dorg.gradle.jvmargs=-Xmx384m -Dfile.encoding=UTF-8']
    runs=[];started=time.monotonic();report=dict(passed=False,scope=__doc__.strip(),fixtureOnly=True,existingCacheArtifactsEdited=False,wrapperAndDependencyCachesShared=True)
    def run(name,extra=()):
        before=time.monotonic();r=subprocess.run(command+list(extra),cwd=ROOT,capture_output=True,text=True,encoding='utf-8',errors='replace',timeout=180)
        log=r.stdout+'\n'+r.stderr;(out/(name+'.log')).write_text(log,encoding='utf-8');runs.append(dict(name=name,exitCode=r.returncode,seconds=round(time.monotonic()-before,2)))
        return r.returncode,log
    try:
        code,_=run('baseline-write',['--write-locks']);assert code==0
        locked=root/'gradle.lockfile';lock_sha=hashlib.sha256(locked.read_bytes()).hexdigest();metadata_sha=hashlib.sha256(meta.read_bytes()).hexdigest()
        code,_=run('baseline-strict');assert code==0
        jar=root/'repo/test/xallor/guard/library/1.0/library-1.0.jar';jar.write_bytes(golden['1.0']+b'changed-by-guard-probe')
        expected=hashlib.sha256(golden['1.0']).hexdigest();actual=hashlib.sha256(jar.read_bytes()).hexdigest();assert expected!=actual
        code,log=run('tampered-binary');assert code!=0 and 'Dependency verification failed' in log and 'library-1.0.jar' in log
        reports=list((root/'build/reports/dependency-verification').rglob('*.html'))
        assert any(expected in p.read_text(encoding='utf-8') and actual in p.read_text(encoding='utf-8') for p in reports),'Missing actual checksum mismatch report'
        report['tamperedBinary']=dict(expectedSha256=expected,actualSha256=actual,rejectedByRealGradle=True)
        jar.write_bytes(golden['1.0']);file.write_text(build.replace('VERSION','2.0'),encoding='utf-8')
        code,log=run('version-mismatch');assert code!=0 and 'strictly 1.0' in log and 'test.xallor.guard:library:2.0' in log and 'Dependency version enforced by Dependency Locking' in log
        report['versionMismatchRejectedByRealGradle']=True
        file.write_text(build.replace('VERSION','1.0'),encoding='utf-8');code,_=run('restored-strict');assert code==0
        assert hashlib.sha256(locked.read_bytes()).hexdigest()==lock_sha and hashlib.sha256(meta.read_bytes()).hexdigest()==metadata_sha
        report.update(passed=True,lockfileUnchanged=True,verificationMetadataUnchanged=True,fixtureRestored=True)
    finally:
        report.update(runs=runs,seconds=round(time.monotonic()-started,2));(out/'summary.json').write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8');print(json.dumps(report,indent=2))


if __name__=='__main__':main()
