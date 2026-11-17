"""Create the approved Maven module descriptors without starting services."""
from pathlib import Path
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[1]
ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
for module in ET.parse(root / 'pom.xml').findall('m:modules/m:module', ns):
    name = module.text
    target = root / name / 'pom.xml'
    if target.exists():
        continue
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(f'''<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <parent>
    <groupId>com.roamly</groupId>
    <artifactId>roamly-cloud</artifactId>
    <version>1.0.0-SNAPSHOT</version>
  </parent>
  <artifactId>{name}</artifactId>
  <packaging>pom</packaging>
</project>
''', encoding='utf-8')
print('Maven module descriptors ready; application implementations remain pending.')
