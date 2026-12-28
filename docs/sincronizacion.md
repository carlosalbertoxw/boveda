# Sincronización entre equipos

La misma bóveda en varios equipos, por la red local, sin servidores ni internet. Es opcional: quien
no la activa no abre ningún puerto ni manda nada.

- **La principal** es Bóveda en una computadora. Guarda la bóveda que comparten todos y atiende a
  los demás.
- **Los equipos conectados** (teléfonos u otras computadoras) tienen una copia completa. Consultan y
  guardan en ella siempre, con red o sin ella, y se ponen de acuerdo con la principal cuando la
  encuentran: los dos en la misma red y con la bóveda abierta.

Un teléfono no puede ser la principal: el sistema duerme lo que no está a la vista, y los demás casi
nunca la encontrarían. Dos equipos conectados tampoco se hablan entre sí: lo de uno le llega al otro
pasando por la principal.

## Cómo se ponen de acuerdo

Guardar no espera a nadie: el cambio queda en la copia del equipo y la entrada se apunta como
**pendiente**, en la misma transacción. De cada pendiente se recuerda su **base**: cómo estaba la
última vez que los dos equipos coincidieron. Después, en cuanto se pueda, hay una ronda:

1. El equipo pide lo que cambió en la principal desde la última vez, y lo junta con lo pendiente.
2. Manda lo pendiente, junto con el número del último cambio de la principal que ya juntó.
3. La principal lo acepta solo si nadie cambió nada desde ese número. Si alguien lo hizo, contesta
   *atrasada* y el equipo vuelve al paso 1.

La red nunca se espera con la base ocupada: durante la ronda se puede seguir guardando.

**La bitácora.** Cada escritura en una entrada o en su historial le pone el número siguiente, en la
misma transacción: en Android con disparadores de SQLite y en escritorio dentro de `BaseBoveda`. Una
entrada aparece una sola vez, con el número de su último cambio, y sigue apareciendo después de
borrarla para siempre: es como se enteran los demás. De ella solo queda ese número.

**Los ids** de entradas y contraseñas son al azar. Con una cuenta, dos equipos separados le pondrían
el mismo número a cosas distintas.

**La época** identifica a la base de la principal. Si cambia, el equipo se trae todo otra vez, y lo que
tenía se junta con lo de ella como dos bóvedas distintas.

**Las ramas** sirven para notar que la principal volvió a una copia vieja de su archivo. El número de
cambio no basta: después de restaurar, la cuenta sigue desde más atrás y los mismos números acaban
nombrando cosas distintas. Por eso, la primera vez que algo cambia desde que se abrió la bóveda, la
principal empieza una rama con un nombre al azar, y cada equipo dice en qué número **y en qué rama** se
quedó. Si no coinciden, no puede seguir desde ahí: se trae la bóveda entera y la **junta** con la suya,
así que lo que ella perdió al restaurarse vuelve desde los demás.

### Cuando los dos cambiaron lo mismo

Se comparan tres versiones: la de aquí, la de la principal y la base. Está en `datos/Mezcla.kt`.

| Lo que pasó | Lo que queda |
|---|---|
| Cada uno cambió un campo distinto | Los dos cambios |
| Los dos cambiaron el mismo campo | El de la versión más reciente |
| Los dos cambiaron las notas | Las dos, la más reciente primero |
| Los dos cambiaron la contraseña | La más reciente vale, y la otra queda en el historial |
| Uno borró algo del historial | Sigue borrado |
| Uno la mandó a la papelera y otro la editó | Lo último que se hizo |
| Uno la borró para siempre y otro la editó o la sacó de la papelera | La editada: un borrado se repite, una contraseña perdida no se recupera |

Comparar solo dos versiones no bastaría. Corregir una nota en el teléfono después de cambiar la
contraseña en la computadora haría del teléfono la versión más reciente, y la cuenta volvería a la
contraseña vieja.

«Más reciente» depende del reloj, y por eso cada equipo fecha con la hora de la principal: recuerda la
diferencia con la suya, también mientras está lejos.

**Con el editor abierto.** El editor recuerda la versión con la que se abrió. Si mientras tanto llega
un cambio de esa entrada, no se guarda encima: se avisa y lo tecleado sigue en pantalla.

### Cuando la conexión se corta a media ronda

Cada envío lleva un identificador, que el equipo apunta antes de mandarlo junto con lo que mandó. Si
se pierde la respuesta, en la siguiente ronda —o al volver a abrir la app— lo primero es preguntar en
qué quedó:

- Si entró, lo enviado pasa a ser la base y solo sigue pendiente lo que se haya cambiado después.
- Si la principal no lo conoce, lo **anula** en ese momento: si llegara tarde, ya no entraría. Todo
  sigue pendiente y se vuelve a mandar.

Así nada se guarda dos veces, y a la persona no hay que preguntarle nada. La principal recuerda los
envíos durante 30 días.

## Vincular un equipo

La principal enseña un QR (o el mismo código como texto) con sus direcciones, el puerto, la huella de
su certificado y un código. Enseñarlo pide la contraseña maestra, y conectarse también: los dos lados
le dan su bóveda entera al otro.

- El código tiene 128 bits, sirve **una vez**, caduca a los 5 minutos y se anula tras 5 fallos.
- El equipo recibe una llave propia de 256 bits. La principal solo guarda su huella.
- La primera copia se guarda completa o no se guarda: si se corta, el equipo queda como estaba.
- **Lo que tuviera el equipo no se pierde:** se junta con lo de la principal igual que al importar un
  respaldo, y la misma cuenta es la que coincide en título y usuario. Lo que ella no tenía le llega
  en la siguiente ronda.
- El equipo solo acepta un código que lleve a direcciones IP de la red local. Un QR ajeno no puede
  mandarlo a internet, ni a un nombre que habría que preguntarle a alguien de fuera.
- Un equipo desvinculado sigue guardando en su copia. Si vuelve a vincularse con la misma principal,
  se retoma donde se quedó. Si lo desconectó su dueño, ya no recuerda de dónde venía y se juntan como
  dos bóvedas que no se conocen: lo que uno borrara mientras tanto puede volver desde el otro.

Cada equipo conserva su contraseña maestra, su frase y su freno a la fuerza bruta. La maestra no
viaja nunca.

## Por la red

- **HTTPS con TLS 1.2 o 1.3**, y solo con cifrados AEAD. El certificado lo genera la principal y el
  equipo acepta **exactamente ese**, por la huella que venía en el QR. Ninguna autoridad certificadora
  puede avalar otro, así que nadie en la red se puede poner en medio.
- La principal solo contesta a direcciones de la red local.
- **Puertos TCP 47710 a 47719**, el primero libre. La primera vez, el cortafuegos del sistema puede
  preguntar; basta con permitir las redes privadas.
- Si a la principal le cambia la dirección, el equipo la busca por UDP en esos mismos puertos. La
  pregunta va con un número al azar y no dice a quién se busca. La respuesta solo sirve para saber
  dónde probar: quien conteste tiene que presentar después el certificado correcto.
- Cada equipo pregunta por novedades y la principal contesta en cuanto las hay, o a los 5 segundos. Si
  no la encuentra, vuelve a buscarla cada vez más espaciado, hasta cada 15 segundos. En segundo plano
  el teléfono no pregunta.

No encontrar a la principal es lo normal, y se dice como **sin conexión**. Si lo que falla no es la red
sino algo en este equipo, se dice aparte y queda anotado en *Ajustes › Fallos recientes*: cuándo, qué se
estaba haciendo y el tipo de error. Nunca lo que hay en la bóveda, ni el mensaje del error, que podría
traerlo. La lista se queda en ese equipo.

Los dos equipos tienen que hablar la misma `VERSION_PROTOCOLO`. Hay que subirla al cambiar un mensaje,
o al agregar a las entradas algo que un equipo sin actualizar perdería.

## Lo que esto no cubre

- **Desvincular no borra la copia.** El equipo ya no puede conectarse, pero lo que tenía sigue en él,
  cifrado con su contraseña maestra. Si se perdió o lo robaron, hay que cambiar las contraseñas
  importantes.
- **Quien vea el QR y esté en la misma red puede vincularse** mientras el código siga vivo. La
  principal enseña el nombre de cada equipo que entra y lo lista en Sincronización.
- **Si los dos editan el mismo título, usuario o sitio, la versión más vieja se pierde.** El historial
  solo guarda contraseñas. De las notas se conservan las dos.
- **Restaurar una copia vieja de la principal no deshace nada en los demás.** Lo que ellos tenían vuelve,
  y con ello algo que se hubiera borrado puede reaparecer. Para volver atrás de verdad hay que
  desvincular antes a los equipos.
- **Lo pendiente solo existe en ese equipo** hasta que encuentre a la principal. Si se pierde antes,
  se pierde con él.
- **Lo borrado sin conexión deja rastro hasta la siguiente ronda.** La base de una entrada pendiente
  guarda cómo era, cifrada dentro de la bóveda. Se quita al mandar el cambio o al desconectar el
  equipo.
- **La papelera de un equipo conectado la vacía la principal** a los 30 días; mientras no la encuentre,
  lo vencido sigue ahí.
- **Un equipo vinculado puede cambiar y borrar todo**, igual que la principal. No es una copia de
  seguridad: un borrado llega a todos. Para eso está el respaldo.
- **Hay redes que no dejan que sus equipos se hablen**, como muchas de invitados. Ahí no funciona.

## Dónde está cada cosa

| | |
|---|---|
| `boveda-nucleo/…/sincronizacion/Sincronizacion.kt` | El papel de este equipo; por aquí pasa toda escritura |
| `…/Principal.kt` · `…/Secundario.kt` | Los dos lados de la conversación |
| `…/Ramas.kt` | Cómo se nota que la principal volvió a una copia vieja |
| `…/Pendientes.kt` | Lo que un equipo guardó y la principal aún no tiene |
| `boveda-nucleo/…/datos/Mezcla.kt` | Qué queda de una entrada que cambió en los dos lados |
| `…/Almacen.kt` | Lo que cada app tiene que ofrecer de su base |
| `…/Protocolo.kt` | Los mensajes, el código de vínculo y su versión |
| `…/Tls.kt` · `…/CanalHttps.kt` · `…/Vecindario.kt` | Certificado, conexión y búsqueda en la red |
| `boveda-desktop/…/escritorio/ServidorHttps.kt` | La puerta de la principal |
| `boveda-desktop/…/datos/AlmacenBoveda.kt` · `boveda-android/…/datos/AlmacenRoom.kt` | La base de cada app |

`SincronizacionTest`, en escritorio, monta varias bóvedas reales que se hablan por HTTPS y corta la
conexión en cada punto; una de ellas deja a tres equipos hacer de todo al azar y comprueba que acaben
iguales y sin perder ninguna contraseña. `MezclaTest`, en el núcleo, prueba las reglas de la tabla.
`AlmacenRoomTest`, en Android, conecta un teléfono sobre la base de Room.
