/* Arkham Asylum's UE3 objects as the host reads them (asylum_objects.c). Game thread, machine owned. */
#pragma once
#include <stddef.h>
#include <stdint.h>

int ob_ready(void);
int ob_name_text(uint32_t index, char *out, size_t size);
int ob_object_name(uint32_t object, char *out, size_t size);
int ob_name_of(uint32_t object, const char *expected);
uint32_t ob_class(uint32_t object);
uint32_t ob_outer(uint32_t object);
int ob_is_a(uint32_t cls, const char *expected);
uint32_t ob_object_count(void);
uint32_t ob_object_at(uint32_t index);
uint32_t ob_find(const char *name, const char *class_name);
uint32_t ob_property(uint32_t cls, const char *name);
uint32_t ob_property_offset(uint32_t property);
uint32_t ob_bool_mask(uint32_t property);
int ob_read_bool(uint32_t object, uint32_t property);
void ob_probe_tick(void);

/* The right stick's camera speed in percent of the game's own, for a change while it runs: any thread sets it, the
 * game thread's next tick puts it into the key bindings. */
void ob_camera_speed(int percent);
void ob_camera_tick(void);

/* The player's situation, polled on the game thread (ob_gameplay_tick) and read from any thread. */
enum {
    OB_STATE_UNKNOWN = -1,
    OB_STATE_GAMEPLAY = 1, OB_STATE_PROMPT = 2, OB_STATE_NO_PLAYER = 4, OB_STATE_MOVIE = 8,
    OB_STATE_CINEMATIC = 16, OB_STATE_MENU = 32, OB_STATE_PAUSED = 64, OB_STATE_MINIGAME = 128,
};
void ob_gameplay_tick(void);
int ob_gameplay_state(void);
