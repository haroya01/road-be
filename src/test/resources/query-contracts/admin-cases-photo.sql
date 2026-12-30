select o1_0.id,o1_0.generation,o1_0.handle,o1_0.lease_until,o1_0.state from admin_operator o1_0 where o1_0.id=? for update of o1_0
select mc1_0.kind,mc1_0.target from moderation_cases mc1_0 where mc1_0.case_number=?
select pf1_0.moderation_hidden from people_flags pf1_0 where pf1_0.id=? for update of pf1_0
select mc1_0.case_number,mc1_0.first_at,mc1_0.hidden_at,mc1_0.hidden_by,mc1_0.kind,mc1_0.last_at,mc1_0.pending_count,mc1_0.round_no,mc1_0.target,mc1_0.total_count,mc1_0.version from moderation_cases mc1_0 where mc1_0.case_number=? for update of mc1_0
select fp1_0.object_key from flag_photos fp1_0 join people_flags pf1_0 on pf1_0.id=fp1_0.flag where fp1_0.flag=? and pf1_0.photo_hash is not null and (exists(select 1 from flag_receipts fr1_0 where fr1_0.flag=pf1_0.id and fr1_0.reported_opened=true and fr1_0.opened_day is not null) or exists(select 1 from flag_hides fh1_0 where fh1_0.flag=pf1_0.id and fh1_0.reported=true))
insert into admin_audit (action,occurred_at,operator_id,outcome,previous_result,reason,target_ref,operation_id) values (?,?,?,?,?,?,?,?)
