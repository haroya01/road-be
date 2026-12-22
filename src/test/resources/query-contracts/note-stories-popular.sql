select d1_0.id,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select r1_0.target from reports r1_0 where r1_0.reporter=? and r1_0.kind=?
select c1_0.id,c1_0.author,c1_0.kind,c1_0.set_label,c1_0.message,c1_0.show_photos,c1_0.back_photo_count,c1_0.publish_at from cards c1_0 left join card_likes cl1_0 on cl1_0.card_id=c1_0.id where c1_0.publish_at<=? and c1_0.moderation_hidden=false and c1_0.author not in (?,?) and c1_0.id not in (?) and c1_0.publish_at>=? group by c1_0.id order by count(cl1_0.card_id) desc,c1_0.id desc limit ?
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.id in (?)
select cl1_0.card_id,count(*),sum(case when cl1_0.device_id=? then 1 else 0 end) from card_likes cl1_0 where cl1_0.card_id in (?,?,?,?,?,?,?,?,?,?,?,?) group by cl1_0.card_id
