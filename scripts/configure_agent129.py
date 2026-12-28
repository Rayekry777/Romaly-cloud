"""Deployment adapter for apps129.py. Copy beside build/scripts/service_identity_keys.py.

Call configure(E, pair, ...) after the existing service pairs are installed and
before serialising trusted-key maps. No connection or file I/O on import.
"""

from datetime import datetime, timedelta, timezone
import re

VOICE_OPTIONS = frozenset({
    "VOICE_ENABLED", "VOICE_AGENT_V2_ENABLED", "VOICE_AUDIO_ENABLED", "VOICE_DOCS_ENABLED", "VOICE_ORIGIN",
    "VOICE_MODEL_ENDPOINT", "VOICE_DEV_OPEN_METEO_ENABLED",
    "VOICE_ASR_MODEL", "VOICE_TTS_MODEL", "VOICE_SPEAKER",
    "VOICE_VERIFIED_FREE_FEATURES", "VOICE_FREE_UNTIL", "VOICE_FREE_DAILY_REQUESTS",
    "DASHSCOPE_API_KEY", "AMAP_WEB_KEY", "ROAMLY_AI_INSTANCE_ID",
    "ROAMLY_DEEPSEEK_FREE_ONLY",
    "ROAMLY_DEEPSEEK_VERIFIED_UNTIL", "ROAMLY_MONITOR_CLOUD",
})
FEATURES = {"PLUS", "FLASH", "ASR", "TTS", "WEATHER", "ROUTE"}
SWITCHES = {"VOICE_ENABLED", "VOICE_AGENT_V2_ENABLED", "VOICE_AUDIO_ENABLED", "VOICE_ACTIONS_ENABLED", "VOICE_DOCS_ENABLED",
            "VOICE_DEV_OPEN_METEO_ENABLED"}


def configure(env, pair, overrides, *, now=None):
    """Only forward explicitly configured options from the restricted agent file."""
    # Deleting a conversation invalidates its active voice sessions and transaction leases.
    if env["identity"].get("SPRING_DATA_REDIS_DATABASE", "0") != env["voice"].get("SPRING_DATA_REDIS_DATABASE", "0"):
        raise ValueError("Identity and voice require the same assistant Redis database")
    unknown = set(overrides) - VOICE_OPTIONS - {"VOICE_ACTIONS_ENABLED", "ROAMLY_AI_EXPECTED_INSTANCES", "VOICE_QUALITY_MANIFEST"}
    if unknown:
        raise ValueError("Unsupported assistant override name")
    for name, value in overrides.items():
        if not isinstance(value, str) or any(ch in value for ch in ("\r", "\n", "\x00")):
            raise ValueError("Invalid single-line value for " + name)
        if (name in SWITCHES or name == "ROAMLY_MONITOR_CLOUD") and value not in ("true", "false"):
            raise ValueError("Expected true or false for " + name)

    manifest = overrides.get("VOICE_QUALITY_MANIFEST", "")
    if manifest and not re.fullmatch("[a-f0-9]{64}", manifest):
        raise ValueError("Invalid candidate manifest digest")
    if overrides.get("VOICE_AGENT_V2_ENABLED") == "true" and not manifest:
        raise ValueError("Agent V2 requires a candidate manifest")

    allowed = {v.strip() for v in overrides.get("VOICE_VERIFIED_FREE_FEATURES", "").split(",") if v.strip()}
    if not allowed <= FEATURES:
        raise ValueError("Unrecognised assistant feature")
    if allowed:
        until = overrides.get("VOICE_FREE_UNTIL", "")
        try:
            valid = until.endswith("Z") and datetime.fromisoformat(until[:-1] + "+00:00") > (
                now or datetime.now(timezone.utc)) + timedelta(seconds=60)
            limit = int(overrides.get("VOICE_FREE_DAILY_REQUESTS", "0"))
        except (ValueError, TypeError):
            raise ValueError("Invalid assistant quota or UTC expiry") from None
        if not valid or not 0 < limit <= 2_147_483_647:
            raise ValueError("Verify free coverage before enabling assistant providers")
        if allowed & {"WEATHER", "ROUTE"} and not overrides.get("AMAP_WEB_KEY", "").strip():
            raise ValueError("AMAP_WEB_KEY required for approved map features")
        if allowed & {"PLUS", "FLASH", "ASR", "TTS"} and not overrides.get("DASHSCOPE_API_KEY", "").strip():
            raise ValueError("DASHSCOPE_API_KEY required for approved AI features")

    # A previous Plus/Flash declaration cannot activate the new text provider.
    text = bool(overrides.get("ROAMLY_DEEPSEEK_FREE_ONLY", ""))
    if text:
        until = overrides.get("ROAMLY_DEEPSEEK_VERIFIED_UNTIL", "")
        try:
            valid = until.endswith("Z") and datetime.fromisoformat(until[:-1] + "+00:00") > (
                now or datetime.now(timezone.utc)) + timedelta(seconds=60)
        except (ValueError, TypeError):
            valid = False
        if (overrides["ROAMLY_DEEPSEEK_FREE_ONLY"] != "deepseek-v4.1-flash-1214" or not valid
                or any(not overrides.get(k, "").strip() for k in ("VOICE_MODEL_ENDPOINT", "DASHSCOPE_API_KEY"))):
            raise ValueError("Verify the exact text snapshot, endpoint, free pool and expiry")

    voice, trade, platform = env["voice"], env["trade"], env["platform"]
    voice["VOICE_AGENT_V2_ENABLED"] = overrides.get("VOICE_AGENT_V2_ENABLED", "false")
    platform["VOICE_QUALITY_MANIFEST"] = manifest
    platform["VOICE_QUALITY_REPORT"] = "/run/roamly/assistant-quality.json" if manifest else ""
    platform["ROAMLY_AI_EXPECTED_INSTANCES"] = overrides.get("ROAMLY_AI_EXPECTED_INSTANCES", "default")
    platform["ROAMLY_MONITOR_CLOUD"] = overrides.get("ROAMLY_MONITOR_CLOUD", "false")
    for name in ("ROAMLY_CONTROL_URL", "ROAMLY_QUOTA_TOKEN"):
        platform.pop(name, None)
        voice.pop(name, None)
    for name in VOICE_OPTIONS:
        if name.startswith("ROAMLY_"):
            voice.pop(name, None)
    for name in VOICE_OPTIONS:
        if name != "ROAMLY_MONITOR_CLOUD" and name in overrides:
            voice[name] = overrides[name]
    voice.pop("VOICE_MODEL", None)
    voice.pop("VOICE_FLASH_MODEL", None)
    voice["VOICE_MODEL_ENDPOINT"] = overrides.get("VOICE_MODEL_ENDPOINT", "")
    voice["VOICE_DEV_OPEN_METEO_ENABLED"] = overrides.get("VOICE_DEV_OPEN_METEO_ENABLED", "false")
    voice.setdefault("VOICE_ENABLED", "true")
    voice.setdefault("VOICE_DOCS_ENABLED", "true")
    voice.setdefault("VOICE_AUDIO_ENABLED", "false")
    voice["VOICE_VERIFIED_FREE_FEATURES"] = ",".join(sorted(allowed))
    if not allowed:
        voice["VOICE_FREE_DAILY_REQUESTS"] = "0"
    if not text and not allowed & {"ASR", "TTS"}:
        voice.pop("DASHSCOPE_API_KEY", None)
    if not allowed & {"WEATHER", "ROUTE"}:
        voice.pop("AMAP_WEB_KEY", None)

    # Keep trade's main Redis DB (3) intact. Only the dedicated lease reader uses voice's DB.
    trade["VOICE_LEASE_DATABASE"] = voice.get("SPRING_DATA_REDIS_DATABASE", "0")
    trade["VOICE_ENABLED"] = voice["VOICE_ENABLED"]
    trade["VOICE_ACTIONS_ENABLED"] = overrides.get("VOICE_ACTIONS_ENABLED", "false")
    if trade["VOICE_ACTIONS_ENABLED"] == "true" and (
            voice["VOICE_ENABLED"] != "true" or not text):
        raise ValueError("Assistant actions require an enabled assistant and a verified text pool")
    voice["VOICE_ACTIONS_ENABLED"] = trade["VOICE_ACTIONS_ENABLED"]
    voice["SPRING_CLOUD_OPENFEIGN_MICROMETER_ENABLED"] = "false"

    # Seata can initialise the pool before Hikari properties are bound. Set the time
    # zone on the JDBC connection itself, preserving the existing .129 override.
    jdbc = trade.get("SPRING_DATASOURCE_URL") or (
        f"jdbc:mysql://{trade.get('DB_HOST', 'mysql')}:{trade.get('DB_PORT', '3306')}/roamly_trade"
        "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=UTF-8")
    if "sessionVariables=" not in jdbc:
        jdbc += ("&" if "?" in jdbc else "?") + "sessionVariables=time_zone=%27%2B08:00%27"
    trade["SPRING_DATASOURCE_URL"] = jdbc
    for domain in ("identity", "product", "trade", "platform"):
        settings = env[domain]
        settings.setdefault("SPRING_FLYWAY_ENABLED", "true")
        settings.update(SPRING_SQL_INIT_MODE="never", SPRING_FLYWAY_CLEAN_DISABLED="true",
                        SPRING_FLYWAY_VALIDATE_ON_MIGRATE="true", SPRING_FLYWAY_BASELINE_ON_MIGRATE="false")

    # Existing voice-identity-v1/v2 remain trusted during rollout. The generator checks
    # stored key scopes for exact equality, so never silently expand an existing credential.
    pair("voice", "-", "voice-identity-v2",
         "identity.consumer.verify identity.memory.read identity.memory.express")
    pair("voice", "-", "voice-identity-v3",
         "identity.consumer.verify identity.memory.read identity.memory.express identity.history.read identity.history.write")
    pair("identity", "LEARNING", "identity-learning-v1", "trade.learning.read")
    pair("voice", "AI", "voice-platform-ai-v1", "platform.ai.sync", "ROAMLY_AI_TRUSTED_KEYS")
    pair("platform", "RETENTION", "platform-retention-v1", "identity.retention.preview")
