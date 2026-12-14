#!/usr/bin/env python3
"""Merge library AAR manifest entries (permissions + application children)
into the app manifest, like AGP's manifest merger would for our simple case."""
import glob
import os
import sys
import xml.etree.ElementTree as ET

ANDROID = "http://schemas.android.com/apk/res/android"
ET.register_namespace("android", ANDROID)
ET.register_namespace("tools", "http://schemas.android.com/tools")

app_manifest, aar_dir, out_path = sys.argv[1], sys.argv[2], sys.argv[3]
tree = ET.parse(app_manifest)
root = tree.getroot()
app = root.find("application")

existing_perms = {
    el.get(f"{{{ANDROID}}}name")
    for el in root.findall("uses-permission")
}
existing_components = {
    (el.tag, el.get(f"{{{ANDROID}}}name"))
    for el in list(app)
}

for manifest in sorted(glob.glob(os.path.join(aar_dir, "*", "AndroidManifest.xml"))):
    lib_root = ET.parse(manifest).getroot()
    for perm in lib_root.findall("uses-permission"):
        name = perm.get(f"{{{ANDROID}}}name")
        # GhostMesh must never gain INTERNET from a library.
        if name == "android.permission.INTERNET":
            continue
        if name not in existing_perms:
            root.insert(0, perm)
            existing_perms.add(name)
    lib_app = lib_root.find("application")
    if lib_app is None:
        continue
    for child in list(lib_app):
        key = (child.tag, child.get(f"{{{ANDROID}}}name"))
        if key not in existing_components:
            app.append(child)
            existing_components.add(key)

tree.write(out_path, encoding="utf-8", xml_declaration=True)
print(f"Merged manifest written to {out_path}")
