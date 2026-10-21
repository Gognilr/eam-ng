-- Q-582负责人已确认：扩展拆装来源种类，旧三种语义不变。
alter table asset.business_write_receipt drop constraint ck_business_write_kind;
alter table asset.business_write_receipt add constraint ck_business_write_kind
    check (write_kind in ('USE_STATUS','TECH_STATUS','EVENT','INSTALLATION'));
