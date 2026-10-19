insert into sys.cfg_param (code,module_code,name,value_type,default_value,description)
values ('print.pdf.timeout-seconds','print','PDF 生成超时秒数','INTEGER','30','P3 5；离线 Chromium 单批 PDF 生成超时'),
       ('print.pdf.max-batch-size','print','PDF 单批最大张数','INTEGER','100','P3 5；批量打印资源保护上限');
