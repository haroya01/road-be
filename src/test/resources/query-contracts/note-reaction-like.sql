select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select c1_0.author from cards c1_0 where c1_0.id=? and c1_0.publish_at<=? and c1_0.moderation_hidden=false for update of c1_0
select b1_0.blocked from blocks b1_0 where b1_0.blocker=? and b1_0.blocked=?
select r1_0.id from reports r1_0 where r1_0.reporter=? and r1_0.kind=? and r1_0.target=? limit ?
select cl1_0.card_id,cl1_0.device_id from card_likes cl1_0 where (cl1_0.card_id,cl1_0.device_id) in ((?,?))
insert into card_likes (card_id,device_id) values (?,?)
