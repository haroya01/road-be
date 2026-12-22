select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select c1_0.id,c1_0.author,c1_0.back_photo_count,c1_0.fingerprint,c1_0.kind,c1_0.message,c1_0.moderation_hidden,c1_0.publish_at,c1_0.request_hash,c1_0.second_station_id,c1_0.set_label,c1_0.show_photos,c1_0.station_id from cards c1_0 where c1_0.id=? and c1_0.author=? for update of c1_0
select si1_0.object_key from card_images si1_0 where si1_0.card_id=?
delete from cards where id=?
