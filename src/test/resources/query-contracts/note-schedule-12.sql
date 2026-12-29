select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select c1_0.id,c1_0.author,c1_0.back_photo_count,c1_0.fingerprint,c1_0.kind,c1_0.message,c1_0.moderation_hidden,c1_0.publish_at,c1_0.request_hash,c1_0.second_station_id,c1_0.set_label,c1_0.show_photos,c1_0.station_id from cards c1_0 where c1_0.author=? and c1_0.request_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
insert into cards (author,back_photo_count,fingerprint,kind,message,moderation_hidden,publish_at,request_hash,second_station_id,set_label,show_photos,station_id,id) values (?,?,?,?,?,?,?,?,?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
insert into card_images (object_key,published,card_id,role,position) values (?,?,?,?,?)
