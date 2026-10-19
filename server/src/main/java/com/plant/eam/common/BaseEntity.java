package com.plant.eam.common;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.Version;
import java.time.OffsetDateTime;
import java.util.UUID;

/** Standard optimistic-locking and audit columns for persistent entities. */
public abstract class BaseEntity {

    @TableId(value = "id", type = IdType.INPUT)
    private UUID id;

    @TableField("created_at")
    private OffsetDateTime createdAt;

    @TableField("created_by")
    private UUID createdBy;

    @TableField("updated_at")
    private OffsetDateTime updatedAt;

    @TableField("updated_by")
    private UUID updatedBy;

    @Version
    @TableField("version")
    private Integer version;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(OffsetDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(UUID createdBy) {
        this.createdBy = createdBy;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(OffsetDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public UUID getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(UUID updatedBy) {
        this.updatedBy = updatedBy;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }
}
