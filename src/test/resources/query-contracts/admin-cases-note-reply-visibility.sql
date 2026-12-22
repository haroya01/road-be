select o1_0.id,o1_0.generation,o1_0.handle,o1_0.lease_until,o1_0.state from admin_operator o1_0 where o1_0.id=? for update of o1_0
select aa1_0.operation_id,aa1_0.action,aa1_0.occurred_at,aa1_0.operator_id,aa1_0.outcome,aa1_0.previous_result,aa1_0.reason,aa1_0.target_ref from admin_audit aa1_0 where aa1_0.operation_id=?
select mc1_0.kind,mc1_0.target from moderation_cases mc1_0 where mc1_0.case_number=?
select n1_0.id,n1_0.body,n1_0.category,n1_0.created_at,n1_0.device_id,n1_0.line_id,n1_0.moderation_hidden,n1_0.parent_id,n1_0.station_id from notes n1_0 where n1_0.parent_id is null and n1_0.id=(select coalesce(n2_0.parent_id,n2_0.id) from notes n2_0 where n2_0.id=?) for update of n1_0
select n1_0.id,n1_0.body,n1_0.category,n1_0.created_at,n1_0.device_id,n1_0.line_id,n1_0.moderation_hidden,n1_0.parent_id,n1_0.station_id from notes n1_0 where n1_0.id=? and n1_0.parent_id=? for update of n1_0
select mc1_0.case_number,mc1_0.first_at,mc1_0.hidden_at,mc1_0.hidden_by,mc1_0.kind,mc1_0.last_at,mc1_0.pending_count,mc1_0.round_no,mc1_0.target,mc1_0.total_count,mc1_0.version from moderation_cases mc1_0 where mc1_0.case_number=? for update of mc1_0
insert into moderation_decisions (case_number,decided_at,decision,previous_hidden_by,round_no) values (?,?,?,?,?)
update moderation_cases set first_at=?,hidden_at=?,hidden_by=?,kind=?,last_at=?,pending_count=?,round_no=?,target=?,total_count=?,version=? where case_number=? and version=?
insert into admin_audit (action,occurred_at,operator_id,outcome,previous_result,reason,target_ref,operation_id) values (?,?,?,?,?,?,?,?)
update notes set body=?,category=?,created_at=?,device_id=?,line_id=?,moderation_hidden=?,parent_id=?,station_id=? where id=?
