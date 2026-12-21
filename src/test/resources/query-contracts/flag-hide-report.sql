select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select pf1_0.moderation_hidden from people_flags pf1_0 where pf1_0.id=? for update of pf1_0
select fr1_0.hidden,fr1_0.opened_day,fr1_0.reported_opened from flag_receipts fr1_0 where fr1_0.viewer=? and fr1_0.flag=? for update of fr1_0
update flag_receipts fr1_0 set hidden=true,reported_opened=? where fr1_0.viewer=? and fr1_0.flag=?
select r1_0.id from reports r1_0 where r1_0.reporter=? and r1_0.kind=? and r1_0.target=? limit ?
insert into reports (created_at,kind,note,reason,reporter,target) values (?,?,?,?,?,?)
