/* - Fix for Termux
   If you run mprotect with the PROT_EXEC flag,
   then the error "Permission denied" is displayed.

   Cause: https://github.com/termux/proot/commit/89bfa991cb3cb7fc78099d06d0f7e7c840cb62d1
   Issue: https://github.com/termux-pacman/glibc-packages/issues/49
   Solution: https://stackoverflow.com/questions/59303617/c-mprotect-for-read-write-and-execute

   Pocket Foundry runs no proot, but Android's SELinux refuses with the same EACCES to make
   a written page of a mapped file executable (execmod), which a driver or the game could ask
   for inside a mapping.
*/

#include <errno.h>
#include <sys/mman.h>
#include <sysdep.h>
#include <sys/syscall.h>
#include <stdlib.h>
#include <string.h>
#include <fcntl.h>

#ifdef SHARED
# include <not-cancel.h>
# define GLOBAL_READ_SIZE 1024

/* As Termux's, an address that starts a mapping is left alone. */
static int __inside_readable_mapping(unsigned long addr, size_t len) {
	char buff[GLOBAL_READ_SIZE];
	unsigned long start = 0, end = 0;
	int field = 0, found = 0, res = 0;
	ssize_t got;
	int map = __open_nocancel("/proc/self/maps", O_RDONLY|O_CLOEXEC);
	if (map < 0)
		return 0;
	while (!found && (got = __read_nocancel(map, buff, sizeof(buff))) > 0) {
		for (ssize_t i = 0; i < got && !found; i++) {
			char c = buff[i];
			int digit = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : -1;
			if (c == '\n') {
				field = 0;
				start = end = 0;
			} else if (field < 2 && digit >= 0) {
				if (field == 0)
					start = start << 4 | digit;
				else
					end = end << 4 | digit;
			} else if (field < 2) {
				field++;
			} else if (field == 2) {
				found = addr >= start && addr < end;
				res = found && addr != start && c == 'r' && len <= end - addr;
				field = 3;
			}
		}
	}
	__close_nocancel_nostatus(map);
	return res;
}
#endif // SHARED

int __mprotect(void *addr, size_t len, int prot) {
	int res = INLINE_SYSCALL_CALL(mprotect, addr, len, prot);
#ifdef SHARED
	if (res == -1 && errno == EACCES && prot & PROT_EXEC && __inside_readable_mapping((unsigned long)addr, len)) {
		int mmap_flags = MAP_PRIVATE|MAP_ANONYMOUS|MAP_FIXED;
		if (prot & PROT_GROWSDOWN)
			mmap_flags |= MAP_GROWSDOWN;
		void *copy = malloc(len);
		if (copy == NULL) {
			__set_errno(EACCES);
			return -1;
		}
		memcpy(copy, addr, len);
		void *mapped = mmap(addr, len, PROT_READ|PROT_WRITE|PROT_EXEC, mmap_flags, -1, 0);
		if (mapped != MAP_FAILED)
			memcpy(mapped, copy, len);
		free(copy);
		if (mapped == MAP_FAILED)
			return -1;
		return INLINE_SYSCALL_CALL(mprotect, mapped, len, prot);
	}
#endif // SHARED
	return res;
}

libc_hidden_def(__mprotect)
weak_alias(__mprotect, mprotect)
