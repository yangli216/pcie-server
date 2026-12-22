"""Run only the synthetic QC fixture on IPv4 loopback after a successful Maven test build."""
import argparse
import os
from pathlib import Path
from xml.etree import ElementTree

parser = argparse.ArgumentParser(description='合成质控预览，永不连接现场服务')
parser.add_argument('--loopback', action='store_true', help='用本机 PHIS、AI 测试服务验证住院真实客户端')
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
package = 'com.regionalai.floatingball.server.modules.inpatientqc'
report = root / 'server/target/surefire-reports' / f'TEST-{package}.InpatientQcTest.xml'
if not report.exists():
    raise SystemExit('请先在 pcie-server 执行 mvn -f server/pom.xml test')
tree = ElementTree.parse(report)
if any(int(tree.getroot().get(key, '0')) for key in ['errors', 'failures', 'skipped']):
    raise SystemExit('请先通过住院质控测试')
classpath = tree.find("./properties/property[@name='java.class.path']").get('value')
os.execvp('java', ['java', '-cp', classpath, package + '.InpatientQcPreview'] + (['--loopback'] if args.loopback else []))
