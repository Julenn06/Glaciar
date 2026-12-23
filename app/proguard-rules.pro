# Shizuku arranca el servicio privilegiado por nombre de clase en otro proceso: la clase y su constructor sin
# argumentos tienen que sobrevivir a R8 y conservar el nombre.
-keep class com.julen.glaciar.core.shizuku.PrivilegedService { public <init>(); }
-keep class com.julen.glaciar.core.shizuku.IPrivilegedService { *; }
-keep class com.julen.glaciar.core.shizuku.IPrivilegedService$* { *; }
