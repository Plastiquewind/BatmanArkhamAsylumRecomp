/* UE3's render command ring (FRingBuffer at 0x026B24C0) between the game thread, which writes commands, and the
 * rendering thread (sub_0073DA90), which runs them. The ring has no lock and counts on x86's store order: the writer
 * builds a command, then Commit stores the new write pointer; the reader loads the write pointer, then reads the
 * command. ARM may make those stores visible in the other order. On the Retroid Pocket 5 the rendering thread loaded
 * a command whose vtable was still zero and read guest address 4 when a saved game was chosen, and an earlier run
 * died in the same thread with "Pure virtual function being called". The wraps add the ordering x86 gives for free
 * (the same fix as in the Arkham City and Arkham Origins ports):
 *   sub_00542A10  AllocationContext constructor: reads the read pointer      -> acquire after
 *   sub_00542AD0  AllocationContext::Commit: stores the write pointer         -> release before
 *   sub_00542B40  BeginRead: reads the write pointer, returns the command     -> acquire after
 *   sub_00542B90  FinishRead: stores the read pointer after the command ran   -> release before
 *   sub_005470A0  a thunk that jumps to Commit; the lifter copied Commit's body into it, and most command
 *                 writers call it, so it needs its own fence                  -> release before
 * Without the last one, the rendering thread still found commands (16 bytes each, right below the write pointer)
 * whose vtable was not yet visible: a float such as -1.0 read as a vtable, guest address 0xBF800004.
 * No caller shares a translation unit with these bodies (functions_0068.c, functions_0071.c), so the linker's
 * --wrap reaches every call. */
#include "host.h"

extern void __real_sub_00542A10(void), __real_sub_00542AD0(void), __real_sub_00542B40(void),
    __real_sub_00542B90(void), __real_sub_005470A0(void);
void __wrap_sub_00542A10(void);
void __wrap_sub_00542AD0(void);
void __wrap_sub_00542B40(void);
void __wrap_sub_00542B90(void);
void __wrap_sub_005470A0(void);

void __wrap_sub_00542A10(void) { __real_sub_00542A10(); __atomic_thread_fence(__ATOMIC_ACQUIRE); }
void __wrap_sub_00542AD0(void) { __atomic_thread_fence(__ATOMIC_RELEASE); __real_sub_00542AD0(); }
void __wrap_sub_00542B40(void) { __real_sub_00542B40(); __atomic_thread_fence(__ATOMIC_ACQUIRE); }
void __wrap_sub_00542B90(void) { __atomic_thread_fence(__ATOMIC_RELEASE); __real_sub_00542B90(); }
void __wrap_sub_005470A0(void) { __atomic_thread_fence(__ATOMIC_RELEASE); __real_sub_005470A0(); }
