select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
insert into cards (author,back_photo_count,fingerprint,kind,message,moderation_hidden,publish_at,request_hash,second_station_id,set_label,show_photos,station_id,id) values (?,?,?,?,?,?,?,?,?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
