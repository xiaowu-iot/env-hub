-- 数据完整性按附录 G 判定：状态多一个 CORRECTED（负值、零值、超量程按 8.1.1 b）/ 8.2.1 b）修正过），
-- 保留原值和修正值；原因改成分号连接的原因代码，加长。
-- H2 不支持一条 ALTER 里多个 MODIFY，改列类型每列一条；加列合并成一条。

ALTER TABLE eh_validity_hour MODIFY COLUMN status VARCHAR(16) NOT NULL;
ALTER TABLE eh_validity_hour MODIFY COLUMN reason VARCHAR(255);
-- 判定用的原值（小时平均值）、修正值（没修正为空）、小时数据的标记
ALTER TABLE eh_validity_hour ADD (original_value DECIMAL(18,6), corrected_value DECIMAL(18,6), flag VARCHAR(3));
