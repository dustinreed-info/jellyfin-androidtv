// Copies a few rows of a decoded picture out of the app's own hardware buffer.
// https://developer.android.com/ndk/reference/group/a-hardware-buffer
// https://docs.kernel.org/driver-api/dma-buf.html
#include <android/hardware_buffer_jni.h>
#include <jni.h>
#include <linux/dma-buf.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <unistd.h>

// The first descriptor of the buffer holds the picture. The others are closed again.
static int pictureMemory(const AHardwareBuffer* buffer) {
	int pair[2];
	if (socketpair(AF_UNIX, SOCK_STREAM, 0, pair) != 0) return -1;
	int memory = -1;
	if (AHardwareBuffer_sendHandleToUnixSocket(buffer, pair[0]) == 0) {
		char data[8192];
		alignas(cmsghdr) char control[CMSG_SPACE(sizeof(int) * 32)];
		iovec part{data, sizeof data};
		msghdr message{};
		message.msg_iov = &part;
		message.msg_iovlen = 1;
		message.msg_control = control;
		message.msg_controllen = sizeof control;
		if (recvmsg(pair[1], &message, MSG_CMSG_CLOEXEC) > 0) {
			for (cmsghdr* item = CMSG_FIRSTHDR(&message); item != nullptr; item = CMSG_NXTHDR(&message, item)) {
				if (item->cmsg_level != SOL_SOCKET || item->cmsg_type != SCM_RIGHTS) continue;
				const int* files = reinterpret_cast<const int*>(CMSG_DATA(item));
				const size_t count = (item->cmsg_len - CMSG_LEN(0)) / sizeof(int);
				for (size_t i = 0; i < count; i++) {
					if (memory < 0) memory = files[i];
					else close(files[i]);
				}
			}
		}
	}
	close(pair[0]);
	close(pair[1]);
	return memory;
}

/** Copies `length` bytes from every offset into `out`. Returns the size of the picture memory, or a negative number. */
extern "C" JNIEXPORT jint JNICALL
Java_org_jellyfin_androidtv_ui_playback_FilmLights_copyRows(JNIEnv* env, jclass, jobject hardwareBuffer, jintArray offsets, jint length, jbyteArray out) {
	const jsize rows = env->GetArrayLength(offsets);
	if (length <= 0 || env->GetArrayLength(out) < static_cast<jlong>(rows) * length) return -1;
	const int memory = pictureMemory(AHardwareBuffer_fromHardwareBuffer(env, hardwareBuffer));
	if (memory < 0) return -2;
	const off_t size = lseek(memory, 0, SEEK_END);
	void* mapped = size > 0 ? mmap(nullptr, size, PROT_READ, MAP_SHARED, memory, 0) : MAP_FAILED;
	if (mapped == MAP_FAILED) {
		close(memory);
		return -3;
	}
	dma_buf_sync sync{DMA_BUF_SYNC_START | DMA_BUF_SYNC_READ};
	ioctl(memory, DMA_BUF_IOCTL_SYNC, &sync);
	jint result = static_cast<jint>(size);
	jint* offset = env->GetIntArrayElements(offsets, nullptr);
	for (jsize i = 0; i < rows; i++) {
		if (offset[i] < 0 || static_cast<off_t>(offset[i]) + length > size) {
			result = -4;
			break;
		}
		env->SetByteArrayRegion(out, i * length, length, static_cast<const jbyte*>(mapped) + offset[i]);
	}
	env->ReleaseIntArrayElements(offsets, offset, JNI_ABORT);
	sync.flags = DMA_BUF_SYNC_END | DMA_BUF_SYNC_READ;
	ioctl(memory, DMA_BUF_IOCTL_SYNC, &sync);
	munmap(mapped, size);
	close(memory);
	return result;
}
