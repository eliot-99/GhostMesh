#!/usr/bin/env python3
"""List library manifest packages that have resources, for aapt2 --extra-packages."""
import glob
import os
import sys
import xml.etree.ElementTree as ET

aar_dir = sys.argv[1]
packages = []
for manifest in sorted(glob.glob(os.path.join(aar_dir, "*", "AndroidManifest.xml"))):
    root = ET.parse(manifest).getroot()
    package = root.get("package")
    res_dir = os.path.join(os.path.dirname(manifest), "res")
    if package and os.path.isdir(res_dir) and os.listdir(res_dir):
        packages.append(package)
print(":".join(packages))
