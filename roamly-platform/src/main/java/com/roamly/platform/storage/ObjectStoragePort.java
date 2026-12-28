package com.roamly.platform.storage;

/** platform与具体S3兼容实现之间的私有对象端口。 */
public interface ObjectStoragePort {
    String bucketName();

    /** 仅读取对象键用于内部对账。未提供枚举能力时必须明确报告不可用。 */
    default java.util.List<String> inventory(int limit) { throw new UnsupportedOperationException(); }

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
