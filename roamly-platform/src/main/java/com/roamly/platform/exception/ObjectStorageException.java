package com.roamly.platform.exception;

/** 隔离S3客户端细节的对象存储故障。 */
public class ObjectStorageException extends RuntimeException {
    public ObjectStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
