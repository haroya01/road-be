select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select n1_0.id,n1_0.body,n1_0.category,n1_0.created_at,n1_0.device_id,n1_0.line_id,n1_0.moderation_hidden,n1_0.parent_id,n1_0.station_id from notes n1_0 where n1_0.parent_id is null and n1_0.id=(select coalesce(n2_0.parent_id,n2_0.id) from notes n2_0 where n2_0.id=?) for update of n1_0
select n1_0.id,n1_0.body,n1_0.category,n1_0.created_at,n1_0.device_id,n1_0.line_id,n1_0.moderation_hidden,n1_0.parent_id,n1_0.station_id from notes n1_0 where n1_0.id=? and n1_0.parent_id=? for update of n1_0
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select r1_0.id from reports r1_0 where r1_0.reporter=? and r1_0.kind=? and r1_0.target=? limit ?
select mc1_0.case_number,mc1_0.first_at,mc1_0.hidden_at,mc1_0.hidden_by,mc1_0.kind,mc1_0.last_at,mc1_0.pending_count,mc1_0.round_no,mc1_0.target,mc1_0.total_count,mc1_0.version from moderation_cases mc1_0 where mc1_0.kind=? and mc1_0.target=? for update of mc1_0
insert into reports (created_at,kind,note,reason,reported_nickname,reporter,round_no,target) values (?,?,?,?,?,?,?,?)
update moderation_cases set first_at=?,hidden_at=?,hidden_by=?,kind=?,last_at=?,pending_count=?,round_no=?,target=?,total_count=?,version=? where case_number=? and version=?
update notes set body=?,category=?,created_at=?,device_id=?,line_id=?,moderation_hidden=?,parent_id=?,station_id=? where id=?
