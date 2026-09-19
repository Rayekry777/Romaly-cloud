"""Create Ed25519 service credentials without returning private material to logs."""
import base64
import json
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding,PrivateFormat,PublicFormat,NoEncryption


def generate(caller='roamly-verification',key_id='verification-v1'):
    private=Ed25519PrivateKey.generate()
    encoded=base64.b64encode(private.private_bytes(Encoding.DER,PrivateFormat.PKCS8,NoEncryption())).decode()
    public=base64.b64encode(private.public_key().public_bytes(Encoding.DER,PublicFormat.SubjectPublicKeyInfo)).decode()
    trust={key_id:dict(caller=caller,publicKey=public,scopes=['identity.consumer.verify','identity.consumer.summary'])}
    return encoded,json.dumps(trust,separators=(',',':'))
