select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select cp1_0.id,cp1_0.body,cp1_0.created_at,cp1_0.device_id,cp1_0.expires_at,cp1_0.kind,cp1_0.line_id,cp1_0.moderation_hidden,cp1_0.parent_id,cp1_0.post_number,cp1_0.status from community_posts cp1_0 where cp1_0.id=(select cp2_0.parent_id from community_posts cp2_0 where cp2_0.id=?) for update of cp1_0
select cp1_0.id,cp1_0.body,cp1_0.created_at,cp1_0.device_id,cp1_0.expires_at,cp1_0.kind,cp1_0.line_id,cp1_0.moderation_hidden,cp1_0.parent_id,cp1_0.post_number,cp1_0.status from community_posts cp1_0 where cp1_0.id=? for update of cp1_0
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select cb1_0.blocker,cb1_0.blocked from community_blocks cb1_0 where (cb1_0.blocker,cb1_0.blocked) in ((?,?))
select r1_0.id from reports r1_0 where r1_0.reporter=? and r1_0.kind=? and r1_0.target=? limit ?
select mc1_0.case_number,mc1_0.first_at,mc1_0.hidden_at,mc1_0.hidden_by,mc1_0.kind,mc1_0.last_at,mc1_0.pending_count,mc1_0.round_no,mc1_0.target,mc1_0.total_count,mc1_0.version from moderation_cases mc1_0 where mc1_0.kind=? and mc1_0.target=? for update of mc1_0
insert into reports (created_at,kind,note,reason,reported_nickname,reporter,round_no,target) values (?,?,?,?,?,?,?,?)
update moderation_cases set first_at=?,hidden_at=?,hidden_by=?,kind=?,last_at=?,pending_count=?,round_no=?,target=?,total_count=?,version=? where case_number=? and version=?
update community_posts set body=?,created_at=?,device_id=?,expires_at=?,kind=?,line_id=?,moderation_hidden=?,parent_id=?,post_number=?,status=? where id=?
