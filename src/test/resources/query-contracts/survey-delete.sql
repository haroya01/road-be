select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select s1_0.device from surveyors s1_0 where s1_0.device=?
delete sr1_0 from survey_rides sr1_0 where sr1_0.device=? and sr1_0.ride=?
