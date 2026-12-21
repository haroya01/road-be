select r1_0.id from reports r1_0 where r1_0.reporter=? and r1_0.kind=? and r1_0.target=? limit ?
insert into reports (created_at,kind,note,reason,reporter,target) values (?,?,?,?,?,?)
