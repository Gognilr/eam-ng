alter table sys.file_blob drop constraint if exists file_blob_sha256_key;

alter table sys.file_blob
    add constraint uq_file_blob_sha256_encrypted unique (sha256, encrypted);
