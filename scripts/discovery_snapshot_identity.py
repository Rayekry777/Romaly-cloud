"""Provision independent Discovery snapshot identities without exposing key material."""

import base64
import hashlib
import json

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat, load_der_private_key

from remote import REMOTE_ROOT
from service_identity_keys import generate


DIRECTORY = REMOTE_ROOT + "/discovery-snapshot-identity"
IDENTITIES = {
    "merchant": ("discovery-merchant-reference-v1", "merchant.discovery.reference-read"),
    "product": ("discovery-product-snapshot-v1", "product.discovery.snapshot-read"),
}


def _capture(ssh, command: str) -> str:
    _, stdout, stderr = ssh.exec_command(command)
    output = stdout.read().decode().strip()
    error = stderr.read().decode().strip()
    if stdout.channel.recv_exit_status() != 0:
        raise RuntimeError("Unable to inspect current service environment: " + error[:200])
    return output


def _effective_env(ssh, container: str) -> dict[str, str]:
    values = json.loads(_capture(
        ssh, f"docker inspect {container} --format '{{{{json .Config.Env}}}}'"))
    return dict(item.split("=", 1) for item in values if "=" in item)


def _immutable(sftp, path: str, content: str) -> None:
    try:
        with sftp.open(path) as stream:
            if stream.read().decode() != content:
                raise RuntimeError("Existing Discovery snapshot identity material differs")
    except FileNotFoundError:
        with sftp.open(path, "wx") as stream:
            stream.write(content)
        sftp.chmod(path, 0o600)
    if sftp.stat(path).st_mode & 0o077:
        raise RuntimeError("Discovery snapshot identity file must have mode 600")


def _validated_credential(value: dict, owner: str) -> dict:
    key_id, scope = IDENTITIES[owner]
    trust = value.get("trustedKeys", {})
    entry = trust.get(key_id, {})
    if set(trust) != {key_id} or entry.get("caller") != "roamly-discovery" \
            or entry.get("scopes") != [scope]:
        raise RuntimeError("Discovery snapshot identity authority differs")
    private = load_der_private_key(base64.b64decode(value.get("privateKey", "")), None)
    if not isinstance(private, Ed25519PrivateKey):
        raise RuntimeError("Discovery snapshot identity must use Ed25519")
    public = base64.b64encode(private.public_key().public_bytes(
        Encoding.DER, PublicFormat.SubjectPublicKeyInfo)).decode()
    if public != entry.get("publicKey"):
        raise RuntimeError("Discovery snapshot private/public key pair differs")
    return value


def ensure_discovery_snapshot_identity(ssh, containers: dict[str, str]) -> dict[str, str]:
    """Create immutable caller files and merge each public key into only its receiver."""
    current = {owner: _effective_env(ssh, containers[owner])
               for owner in ("merchant", "product")}
    with ssh.open_sftp() as sftp:
        try:
            sftp.mkdir(DIRECTORY, mode=0o700)
        except IOError:
            sftp.stat(DIRECTORY)
        if sftp.stat(DIRECTORY).st_mode & 0o077:
            raise RuntimeError("Discovery snapshot identity directory must have mode 700")

        credentials = {}
        for owner, (key_id, scope) in IDENTITIES.items():
            path = f"{DIRECTORY}/{owner}-credentials-v1.json"
            try:
                with sftp.open(path) as stream:
                    credential = json.loads(stream.read())
            except FileNotFoundError:
                private, trust = generate("roamly-discovery", key_id, [scope])
                credential = {"privateKey": private, "trustedKeys": json.loads(trust)}
                _immutable(sftp, path, json.dumps(credential, separators=(",", ":")))
            if sftp.stat(path).st_mode & 0o077:
                raise RuntimeError("Discovery snapshot credentials must have mode 600")
            credentials[owner] = _validated_credential(credential, owner)

        merchant_trust = json.loads(current["merchant"].get("INTERNAL_TRUSTED_KEYS_JSON", "{}"))
        product_trust = json.loads(current["product"].get(
            "RAY_INTERNAL_DISCOVERY_TRUSTED_KEYS", "{}"))
        for owner, trust in (("merchant", merchant_trust), ("product", product_trust)):
            key_id, _ = IDENTITIES[owner]
            entry = credentials[owner]["trustedKeys"][key_id]
            if key_id in trust and trust[key_id] != entry:
                raise RuntimeError("Existing Discovery snapshot receiver identity conflicts")
            trust[key_id] = entry

        receiver_contents = {
            "merchant": "INTERNAL_TRUSTED_KEYS_JSON=" + json.dumps(
                merchant_trust, sort_keys=True, separators=(",", ":")) + "\n",
            "product": "RAY_INTERNAL_DISCOVERY_TRUSTED_KEYS=" + json.dumps(
                product_trust, sort_keys=True, separators=(",", ":")) + "\n",
        }
        paths = {}
        for owner, content in receiver_contents.items():
            path = f"{DIRECTORY}/{owner}-receiver-{hashlib.sha256(content.encode()).hexdigest()[:16]}.env"
            _immutable(sftp, path, content)
            paths[owner] = path

        merchant_key, _ = IDENTITIES["merchant"]
        product_key, _ = IDENTITIES["product"]
        caller = (
            "RAY_MERCHANT_DISCOVERY_REFERENCE_URL=http://merchant:8080\n"
            f"RAY_DISCOVERY_MERCHANT_KEY_ID={merchant_key}\n"
            f"RAY_DISCOVERY_MERCHANT_PRIVATE_KEY={credentials['merchant']['privateKey']}\n"
            "RAY_PRODUCT_DISCOVERY_SNAPSHOT_URL=http://product:8080\n"
            f"RAY_DISCOVERY_PRODUCT_KEY_ID={product_key}\n"
            f"RAY_DISCOVERY_PRODUCT_PRIVATE_KEY={credentials['product']['privateKey']}\n")
        caller_path = f"{DIRECTORY}/discovery-caller-{hashlib.sha256(caller.encode()).hexdigest()[:16]}.env"
        _immutable(sftp, caller_path, caller)
        paths["discovery"] = caller_path
    if credentials["merchant"]["privateKey"] == credentials["product"]["privateKey"]:
        raise RuntimeError("Merchant and Product snapshot scopes must not share private keys")
    return paths


def verify_discovery_snapshot_identity(ssh, containers: dict[str, str]) -> dict[str, bool]:
    """Verify only identity metadata; private values remain in process memory."""
    values = {owner: _effective_env(ssh, containers[owner])
              for owner in ("merchant", "product", "discovery")}
    merchant_key, merchant_scope = IDENTITIES["merchant"]
    product_key, product_scope = IDENTITIES["product"]
    merchant_trust = json.loads(values["merchant"].get("INTERNAL_TRUSTED_KEYS_JSON", "{}"))
    product_trust = json.loads(values["product"].get(
        "RAY_INTERNAL_DISCOVERY_TRUSTED_KEYS", "{}"))
    merchant_entry = merchant_trust.get(merchant_key, {})
    product_entry = product_trust.get(product_key, {})
    discovery = values["discovery"]
    valid = (
        merchant_entry.get("caller") == "roamly-discovery"
        and merchant_entry.get("scopes") == [merchant_scope]
        and product_entry.get("caller") == "roamly-discovery"
        and product_entry.get("scopes") == [product_scope]
        and discovery.get("RAY_DISCOVERY_MERCHANT_KEY_ID") == merchant_key
        and bool(discovery.get("RAY_DISCOVERY_MERCHANT_PRIVATE_KEY"))
        and discovery.get("RAY_DISCOVERY_PRODUCT_KEY_ID") == product_key
        and bool(discovery.get("RAY_DISCOVERY_PRODUCT_PRIVATE_KEY"))
        and discovery.get("RAY_MERCHANT_DISCOVERY_REFERENCE_URL") == "http://merchant:8080"
        and discovery.get("RAY_PRODUCT_DISCOVERY_SNAPSHOT_URL") == "http://product:8080")
    if not valid:
        raise RuntimeError("Active Discovery snapshot identity contract differs")
    return {"independentKeyPairs": True, "merchantScopeExact": True,
            "productScopeExact": True, "privateMaterialNotReported": True}
