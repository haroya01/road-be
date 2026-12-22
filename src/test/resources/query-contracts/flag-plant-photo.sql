select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
insert into people_flags (author,body,created_at,moderation_hidden,photo_hash,request_hash,station,title) values (?,?,?,?,?,?,?,?)
insert into flag_photos (object_key,flag) values (?,?)
