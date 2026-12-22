select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select c1_0.id,c1_0.kind,c1_0.set_label,c1_0.station_id,c1_0.second_station_id,c1_0.message,c1_0.publish_at,c1_0.moderation_hidden from cards c1_0 where c1_0.author=? and (c1_0.publish_at<? or (c1_0.publish_at=? and c1_0.id<?)) order by c1_0.publish_at desc,c1_0.id desc limit ?
select si1_0.card_id,si1_0.role,si1_0.position,si1_0.object_key from card_images si1_0 join cards c1_0 on c1_0.id=si1_0.card_id where c1_0.author=? and si1_0.card_id in (?) order by si1_0.card_id,si1_0.role,si1_0.position
select cl1_0.card_id,count(*),sum(case when cl1_0.device_id=? then 1 else 0 end) from card_likes cl1_0 where cl1_0.card_id in (?) group by cl1_0.card_id
