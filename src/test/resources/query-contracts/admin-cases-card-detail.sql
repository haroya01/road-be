select o1_0.id,o1_0.generation,o1_0.handle,o1_0.lease_until,o1_0.state from admin_operator o1_0 where o1_0.id=?
select mc1_0.case_number,mc1_0.first_at,mc1_0.hidden_at,mc1_0.hidden_by,mc1_0.kind,mc1_0.last_at,mc1_0.pending_count,mc1_0.round_no,mc1_0.target,mc1_0.total_count,mc1_0.version from moderation_cases mc1_0 where mc1_0.case_number=?
select r1_0.reason,count(r1_0.id) from reports r1_0 where r1_0.kind=? and r1_0.target=? and r1_0.round_no=? group by r1_0.reason order by count(r1_0.id) desc,r1_0.reason
select c1_0.set_label,c1_0.message,c1_0.moderation_hidden,c1_0.show_photos,c1_0.back_photo_count from cards c1_0 where c1_0.id=? and c1_0.publish_at<=?
select r1_0.id,r1_0.reason,r1_0.note,r1_0.reported_nickname,r1_0.created_at from moderation_cases mc1_0 join reports r1_0 on r1_0.kind=mc1_0.kind and r1_0.target=mc1_0.target where mc1_0.case_number=? and r1_0.round_no=? and r1_0.id>? order by r1_0.id limit ?
select cd1_0.decision,cd1_0.previous_hidden_by,cd1_0.decided_at from moderation_decisions cd1_0 where cd1_0.case_number=? and cd1_0.round_no=?
