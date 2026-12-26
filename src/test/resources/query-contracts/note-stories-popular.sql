select d1_0.id,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select r1_0.target from reports r1_0 where r1_0.reporter=? and r1_0.kind=?
select c2_0.id,c2_0.author,c2_0.kind,c2_0.set_label,c2_0.message,c2_0.show_photos,c2_0.back_photo_count,c2_0.publish_at,p1_0.c1,cl2_0.card_id is not null from (select c1_0.id,count(cl1_0.card_id) from cards c1_0 left join card_likes cl1_0 on cl1_0.card_id=c1_0.id where c1_0.publish_at<=? and c1_0.moderation_hidden=false and c1_0.author not in (?,?) and c1_0.id not in (?) and c1_0.publish_at>=? group by c1_0.id order by count(cl1_0.card_id) desc,c1_0.id desc limit ?) p1_0(c0,c1) join cards c2_0 on c2_0.id=p1_0.c0 left join card_likes cl2_0 on cl2_0.card_id=p1_0.c0 and cl2_0.device_id=? order by p1_0.c1 desc,p1_0.c0 desc
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.id in (?)
