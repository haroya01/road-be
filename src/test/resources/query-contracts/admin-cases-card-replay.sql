select o1_0.id,o1_0.generation,o1_0.handle,o1_0.lease_until,o1_0.state from admin_operator o1_0 where o1_0.id=? for update of o1_0
select aa1_0.operation_id,aa1_0.action,aa1_0.occurred_at,aa1_0.operator_id,aa1_0.outcome,aa1_0.previous_result,aa1_0.reason,aa1_0.target_ref from admin_audit aa1_0 where aa1_0.operation_id=?
