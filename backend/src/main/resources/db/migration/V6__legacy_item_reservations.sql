-- V4 将旧整单申请的金额投影到订单项，但旧整单命令只管理订单额度。
-- 历史整单预留不应成为新的订单项配额；已经启用订单项售后的订单保持原状。
update order_item set reserved_minor=0
where reserved_quantity=0 and order_id not in
 (select order_id from aftersale_case where items_json<>'[]');
