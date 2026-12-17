-- E1: functional extension approved by the user. Existing favourites are preserved.
ALTER TABLE favorite DROP CHECK favorite_chk_1,
 ADD CONSTRAINT favorite_kind CHECK(kind IN ('PERCURSO','DESTINO','LINHA','PARAGEM'));
