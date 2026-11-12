"""Remove UI content fields before persisting missing-permission diagnostics."""
import json
import base64
import xml.etree.ElementTree as ET

WINDOW_ATTRIBUTES={'index','class','package','resource-id','bounds','clickable','enabled','focused','focusable',
                   'scrollable','selected','password','checked','checkable','display-id','rotation'}
PERMISSION_PACKAGES={'com.xallor.app.debug','com.android.permissioncontroller','com.google.android.permissioncontroller'}


def decode_artifact(name,encoded,output):
    try:return base64.b64decode(b''.join(encoded.split()),validate=True)
    except ValueError:
        (output/(name+'.invalid.json')).write_text(json.dumps(dict(artifact=name,error='invalid-base64',
            encodedBytes=len(encoded),rawContentSaved=False),indent=2)+'\n',encoding='utf-8')
        raise ValueError('Invalid artifact transport') from None


def verify_image(name,data,output):
    if name.endswith('.png') and not data.startswith(b'\x89PNG\r\n\x1a\n'):
        (output/(name+'.invalid.json')).write_text(json.dumps(dict(artifact=name,error='invalid-png',
            decodedBytes=len(data),rawContentSaved=False),indent=2)+'\n',encoding='utf-8')
        raise ValueError('Invalid artifact image')


def permission_artifact(name,data):
    if name in {'permission-missing.xml','permission-failure.xml'}:
        root=ET.fromstring(data)
        for node in root.iter():
            node.attrib={k:v for k,v in node.attrib.items() if k in WINDOW_ATTRIBUTES}
            node.text=None;node.tail=None
        return ET.tostring(root,encoding='utf-8',xml_declaration=True)
    if name in {'permission-missing.json','permission-failure.json'}:
        value=json.loads(data)
        value={k:v for k,v in value.items() if k in {'requestedButton','api','currentPackage','cameraGranted','windowContentsRecorded'}}
        if value.get('currentPackage') not in PERMISSION_PACKAGES:value['currentPackage']='other'
        return (json.dumps(value,indent=2)+'\n').encode()
    return data
