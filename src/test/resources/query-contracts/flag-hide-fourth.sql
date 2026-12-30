select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select count(fr1_0.flag)>0 from flag_receipts fr1_0 where fr1_0.viewer=? and fr1_0.flag=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select pf1_0.moderation_hidden from people_flags pf1_0 where pf1_0.id=? for update of pf1_0
select fr1_0.hidden,fr1_0.opened_day,fr1_0.reported_opened from flag_receipts fr1_0 where fr1_0.viewer=? and fr1_0.flag=? for update of fr1_0
update flag_receipts fr1_0 set hidden=true,reported_opened=? where fr1_0.viewer=? and fr1_0.flag=?
select r1_0.id from reports r1_0 where r1_0.reporter=? and r1_0.kind=? and r1_0.target=? limit ?
select mc1_0.case_number,mc1_0.first_at,mc1_0.hidden_at,mc1_0.hidden_by,mc1_0.kind,mc1_0.last_at,mc1_0.pending_count,mc1_0.round_no,mc1_0.target,mc1_0.total_count,mc1_0.version from moderation_cases mc1_0 where mc1_0.kind=? and mc1_0.target=? for update of mc1_0
insert into reports (created_at,kind,note,reason,reported_nickname,reporter,round_no,target) values (?,?,?,?,?,?,?,?)
update moderation_cases set first_at=?,hidden_at=?,hidden_by=?,kind=?,last_at=?,pending_count=?,round_no=?,target=?,total_count=?,version=? where case_number=? and version=?
update people_flags pf1_0 set moderation_hidden=? where pf1_0.id=?
