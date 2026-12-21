select o1_0.id,o1_0.generation,o1_0.handle,o1_0.lease_until,o1_0.state from admin_operator o1_0 where o1_0.id=? for update of o1_0
select aa1_0.operation_id,aa1_0.action,aa1_0.occurred_at,aa1_0.operator_id,aa1_0.outcome,aa1_0.previous_result,aa1_0.reason,aa1_0.target_ref from admin_audit aa1_0 where aa1_0.operation_id=?
select mc1_0.kind,mc1_0.target from moderation_cases mc1_0 where mc1_0.case_number=?
select cp1_0.id,cp1_0.body,cp1_0.created_at,cp1_0.device_id,cp1_0.expires_at,cp1_0.kind,cp1_0.line_id,cp1_0.moderation_hidden,cp1_0.parent_id,cp1_0.post_number,cp1_0.status from community_posts cp1_0 where cp1_0.id=(select cp2_0.parent_id from community_posts cp2_0 where cp2_0.id=?) for update of cp1_0
select cp1_0.body,cp1_0.status,cp1_0.parent_id,cp1_0.expires_at,cp1_0.moderation_hidden from community_posts cp1_0 where cp1_0.id=? for update of cp1_0
select mc1_0.case_number,mc1_0.first_at,mc1_0.hidden_at,mc1_0.hidden_by,mc1_0.kind,mc1_0.last_at,mc1_0.pending_count,mc1_0.round_no,mc1_0.target,mc1_0.total_count,mc1_0.version from moderation_cases mc1_0 where mc1_0.case_number=? for update of mc1_0
insert into moderation_decisions (case_number,decided_at,decision,previous_hidden_by,round_no) values (?,?,?,?,?)
update moderation_cases set first_at=?,hidden_at=?,hidden_by=?,kind=?,last_at=?,pending_count=?,round_no=?,target=?,total_count=?,version=? where case_number=? and version=?
update community_posts cp1_0 set moderation_hidden=? where cp1_0.id=?
insert into admin_audit (action,occurred_at,operator_id,outcome,previous_result,reason,target_ref,operation_id) values (?,?,?,?,?,?,?,?)
