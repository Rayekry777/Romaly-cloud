package com.roamly.infrastructure.security;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.time.Clock;
import java.util.*;

/** 短期Ed25519服务请求签名；接收方仅持公钥，不获得调用方私钥。 */
public final class ServiceRequestProof {
    public static final String TOKEN="X-Roamly-Service-Token";
    public static final String CALLER="X-Roamly-Caller";
    public static final String REQUEST_ID="X-Roamly-Request-Id";
    public static final long WINDOW_SECONDS=30;

    /** 所有可影响调用身份和事务归属的上下文都纳入签名；不在日志中输出本对象。 */
    public record Request(String audience,String caller,String method,String path,String query,
                          String requestId,String traceparent,String authorization,String xid,
                          String idempotencyKey,byte[] body) {
        public Request { body=body==null ? new byte[0]:body.clone(); }
        @Override public byte[] body() { return body.clone(); }
        @Override public String toString() { return "ServiceRequest[redacted]"; }
    }

    /** keyId允许轮换期间并存；nonce由调用器逐次生成，重试必须重新签名。 */
    public static String sign(String encodedPrivateKey,String keyId,Request request,Clock clock) {
        if(!keyId.matches("[A-Za-z0-9_-]{1,48}")) throw new IllegalArgumentException("Invalid key ID");
        String prefix="v1."+keyId+"."+clock.instant().getEpochSecond()+"."+UUID.randomUUID();
        try {
            var key=KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(encodedPrivateKey)));
            Signature signer=Signature.getInstance("Ed25519"); signer.initSign(key); signer.update(message(prefix,request));
            return prefix+"."+Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
        } catch(GeneralSecurityException exception) { throw new IllegalArgumentException("Invalid service signing key",exception); }
    }

    /** 校验目标、时间与签名，返回供接收方原子去重的nonce；任何不合法凭据均返回null。 */
    public static String verify(String token,PublicKey publicKey,Request request,Clock clock) {
        if(token==null || token.length()>256 || request.caller()==null
                || !request.caller().matches("roamly-[a-z-]{1,32}") || request.requestId()==null
                || !request.requestId().matches("[A-Za-z0-9._:-]{1,128}") || request.traceparent()==null
                || !request.traceparent().matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) return null;
        String[] fields=token.split("\\.",-1);
        if(fields.length!=5 || !fields[0].equals("v1") || !fields[1].matches("[A-Za-z0-9_-]{1,48}")
                || !fields[2].matches("[0-9]{1,12}") || !fields[3].matches("[0-9a-f-]{36}")) return null;
        try {
            long now=clock.instant().getEpochSecond(),issued=Long.parseLong(fields[2]);
            if(issued<now-WINDOW_SECONDS || issued>now+WINDOW_SECONDS) return null;
            Signature verifier=Signature.getInstance("Ed25519");verifier.initVerify(publicKey);
            verifier.update(message(String.join(".",Arrays.copyOf(fields,4)),request));
            return verifier.verify(Base64.getUrlDecoder().decode(fields[4])) ? fields[3]:null;
        } catch(GeneralSecurityException | IllegalArgumentException exception) { return null; }
    }

    /** 启动时解析受信公钥，配置错误阻止启动。 */
    public static PublicKey publicKey(String encoded) {
        try { return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(encoded))); }
        catch(GeneralSecurityException | IllegalArgumentException exception) { throw new IllegalArgumentException("Invalid trusted service public key",exception); }
    }

    private static byte[] message(String prefix,Request r) {
        try {
            String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(r.body()));
            String text=java.util.stream.Stream.of("roamly-service-request-v1",prefix,r.audience(),r.caller(),r.method(),
                    r.path(),r.query(),r.requestId(),signedTraceContext(r.traceparent()),r.authorization(),r.xid(),r.idempotencyKey(),digest)
                .map(value->Base64.getUrlEncoder().withoutPadding().encodeToString((value==null ? "":value).getBytes(StandardCharsets.UTF_8)))
                .collect(java.util.stream.Collectors.joining("."));
            return text.getBytes(StandardCharsets.UTF_8);
        } catch(NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }

    /** Feign observation creates a child span after request interceptors; bind trace identity and flags, not its mutable parent span ID. */
    private static String signedTraceContext(String traceparent) {
        if(traceparent==null || !traceparent.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]"))
            return traceparent;
        String[] fields=traceparent.split("-",-1);
        return fields[0]+"-"+fields[1]+"-"+fields[3];
    }
}
