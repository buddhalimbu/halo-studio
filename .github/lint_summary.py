import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
issues = root.findall("issue")
print(f"{len(issues)} issues")
for i in issues:
    loc = i.find("location")
    where = f"{loc.get('file','?').split('/halo-studio/')[-1]}:{loc.get('line','?')}" if loc is not None else "?"
    print(f"[{i.get('id')}] {where}: {i.get('message')}")
