select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select c1_0.id,c1_0.kind,c1_0.set_label,c1_0.station_id,c1_0.second_station_id,c1_0.message,c1_0.publish_at,c1_0.moderation_hidden from cards c1_0 where c1_0.author=? order by c1_0.publish_at desc,c1_0.id desc limit ?
