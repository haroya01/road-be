select o1_0.id,o1_0.generation,o1_0.handle,o1_0.lease_until,o1_0.state from admin_operator o1_0 where o1_0.id=? for update of o1_0
select ca1_0.id,ca1_0.consumed_at,ca1_0.purpose from admin_approvals ca1_0 where ca1_0.id=?
insert into admin_approvals (consumed_at,purpose,id) values (?,?,?)
insert into admin_audit (action,occurred_at,operator_id,outcome,previous_result,reason,target_ref,operation_id) values (?,?,?,?,?,?,?,?)
update admin_operator set generation=?,lease_until=?,state=? where id=?
