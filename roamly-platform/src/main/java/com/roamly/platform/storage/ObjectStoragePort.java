package com.roamly.platform.storage;

/** platform与具体S3兼容实现之间的私有对象端口。 */
public interface ObjectStoragePort {
    String bucketName();

    void put(String objectKey, String contentType, byte[] content);

    StoredObject get(String objectKey);

    void delete(String objectKey);

    /** 读取结果防御性复制，避免调用方修改共享内容。 */
    record StoredObject(byte[] content, String contentType) {
        public StoredObject {
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }
}
