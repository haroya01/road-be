select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
insert into people_flags (author,body,created_at,moderation_hidden,photo_hash,request_hash,station,title) values (?,?,?,?,?,?,?,?)
select pf1_0.id,pf1_0.author,pf1_0.body,pf1_0.created_at,pf1_0.moderation_hidden,pf1_0.photo_hash,pf1_0.request_hash,pf1_0.station,pf1_0.title from people_flags pf1_0 where pf1_0.author=? and pf1_0.request_hash=?
