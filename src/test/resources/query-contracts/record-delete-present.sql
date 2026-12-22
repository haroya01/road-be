select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
delete dr1_0 from device_records dr1_0 where dr1_0.device=?
update monthly_scores ms1_0 set visible=false where ms1_0.device=? and ms1_0.visible=true
update winter_entries we1_0 set winter_public=false,featured=false where we1_0.device=? and we1_0.winter_public=true
