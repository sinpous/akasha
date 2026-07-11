#ifndef AKASHA_RNNOISE_OS_SUPPORT_H
#define AKASHA_RNNOISE_OS_SUPPORT_H

#include "common.h"

#ifndef OPUS_INLINE
#define OPUS_INLINE inline
#endif

#define OPUS_CLEAR(dst, count) RNN_CLEAR((dst), (count))

#endif
