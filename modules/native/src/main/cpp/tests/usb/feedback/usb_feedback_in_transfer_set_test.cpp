#include "usb/feedback/usb_feedback_in_transfer_set.h"

#include <algorithm>
#include <array>
#include <cassert>
#include <cstdint>
#include <cstring>
#include <new>
#include <string>
#include <utility>
#include <vector>

namespace {

using neri::usb::feedback::FeedbackInCompletion;
using neri::usb::feedback::FeedbackInCompletionConsumer;
using neri::usb::feedback::FeedbackInCompletionStatus;
using neri::usb::feedback::FeedbackInTransferConfig;
using neri::usb::feedback::FeedbackInTransferSet;
using neri::usb::feedback::FeedbackInTransferSetState;
using neri::usb::feedback::FeedbackTransferBackend;

struct RecordedCompletion {
    uint64_t generation = 0;
    uint32_t slot = 0;
    FeedbackInCompletionStatus status = FeedbackInCompletionStatus::TransferError;
    std::vector<uint8_t> payload;
    uint64_t sequence = 0;
    neri::usb::feedback::FeedbackCaptureCount capture;
};

class RecordingConsumer final : public FeedbackInCompletionConsumer {
public:
    bool onFeedbackInCompletion(const FeedbackInCompletion& completion) override {
        RecordedCompletion record;
        record.generation = completion.generation;
        record.slot = completion.slot;
        record.status = completion.status;
        record.sequence = completion.sequence;
        record.capture = completion.capture;
        if (completion.payload != nullptr && completion.payloadBytes > 0) {
            record.payload.assign(
                completion.payload,
                completion.payload + completion.payloadBytes
            );
        }
        completions.push_back(std::move(record));
        return allowResubmit;
    }

    bool allowResubmit = true;
    std::vector<RecordedCompletion> completions;
};

bool contains(const std::vector<libusb_transfer*>& transfers, libusb_transfer* transfer) {
    return std::find(transfers.begin(), transfers.end(), transfer) != transfers.end();
}

void erase(std::vector<libusb_transfer*>* transfers, libusb_transfer* transfer) {
    transfers->erase(std::remove(transfers->begin(), transfers->end(), transfer), transfers->end());
}

class FakeBackend final : public FeedbackTransferBackend {
public:
    ~FakeBackend() override {
        for (libusb_transfer* transfer : allocated) {
            if (std::find(freed.begin(), freed.end(), transfer) == freed.end()) {
                ::operator delete(transfer);
            }
        }
    }

    libusb_transfer* allocateTransfer(int isoPacketCount) override {
        if (isoPacketCount <= 0 || failAllocationAt == allocateCalls) {
            ++allocateCalls;
            return nullptr;
        }
        ++allocateCalls;
        const size_t bytes = sizeof(libusb_transfer) +
            static_cast<size_t>(isoPacketCount) * sizeof(libusb_iso_packet_descriptor);
        auto* transfer = static_cast<libusb_transfer*>(::operator new(bytes));
        std::memset(transfer, 0, bytes);
        transfer->num_iso_packets = isoPacketCount;
        allocated.push_back(transfer);
        return transfer;
    }

    int submitTransfer(libusb_transfer* transfer) override {
        ++submitCalls;
        submitted.push_back(transfer);
        if (failSubmitAt == submitCalls) {
            return LIBUSB_ERROR_IO;
        }
        inFlight.push_back(transfer);
        callbackOwed.push_back(transfer);
        return LIBUSB_SUCCESS;
    }

    // 与 libusb 一致：已请求过取消、或回调已开始投递时返回 NOT_FOUND，回调照样会来
    int cancelTransfer(libusb_transfer* transfer) override {
        cancelled.push_back(transfer);
        if (!contains(inFlight, transfer) || contains(cancelling, transfer)) {
            return LIBUSB_ERROR_NOT_FOUND;
        }
        cancelling.push_back(transfer);
        return cancelResult;
    }

    void freeTransfer(libusb_transfer* transfer) override {
        // 回调投递前释放，libusb 之后会回调到已释放的传输
        assert(!contains(callbackOwed, transfer));
        assert(!contains(freed, transfer));
        freed.push_back(transfer);
        ::operator delete(transfer);
    }

    // libusb 先清掉在途标记再调用回调
    void beginDelivery(size_t slot) {
        assert(slot < allocated.size());
        erase(&inFlight, allocated[slot]);
        erase(&cancelling, allocated[slot]);
    }

    void complete(
        size_t slot,
        libusb_transfer_status transferStatus,
        libusb_transfer_status packetStatus,
        const uint8_t* payload,
        size_t payloadBytes,
        unsigned int actualLength
    ) {
        assert(slot < allocated.size());
        libusb_transfer* transfer = allocated[slot];
        assert(transfer != nullptr);
        assert(contains(callbackOwed, transfer));
        beginDelivery(slot);
        erase(&callbackOwed, transfer);
        if (payload != nullptr && payloadBytes > 0) {
            std::memcpy(transfer->buffer, payload, payloadBytes);
        }
        transfer->status = transferStatus;
        transfer->iso_packet_desc[0].status = packetStatus;
        transfer->iso_packet_desc[0].actual_length = actualLength;
        transfer->callback(transfer);
    }

    struct CapturePacket {
        libusb_transfer_status status = LIBUSB_TRANSFER_COMPLETED;
        unsigned int actualLength = 0;
    };

    void completeCapture(size_t slot, const std::vector<CapturePacket>& packets) {
        libusb_transfer* transfer = allocated.at(slot);
        assert(transfer->num_iso_packets == static_cast<int>(packets.size()));
        beginDelivery(slot);
        erase(&callbackOwed, transfer);
        transfer->status = LIBUSB_TRANSFER_COMPLETED;
        for (size_t index = 0; index < packets.size(); ++index) {
            transfer->iso_packet_desc[index].status = packets[index].status;
            transfer->iso_packet_desc[index].actual_length = packets[index].actualLength;
        }
        transfer->callback(transfer);
    }

    int failAllocationAt = -1;
    int failSubmitAt = -1;
    int allocateCalls = 0;
    int submitCalls = 0;
    int cancelResult = LIBUSB_SUCCESS;
    std::vector<libusb_transfer*> allocated;
    std::vector<libusb_transfer*> submitted;
    std::vector<libusb_transfer*> cancelled;
    std::vector<libusb_transfer*> freed;
    std::vector<libusb_transfer*> inFlight;
    std::vector<libusb_transfer*> cancelling;
    std::vector<libusb_transfer*> callbackOwed;
};

void deliverCancelled(FakeBackend* backend, size_t slot) {
    backend->complete(slot, LIBUSB_TRANSFER_CANCELLED, LIBUSB_TRANSFER_CANCELLED, nullptr, 0, 0);
}

FeedbackInTransferConfig config(uint32_t transferCount = 2) {
    return FeedbackInTransferConfig {
        reinterpret_cast<libusb_device_handle*>(static_cast<uintptr_t>(1)),
        0x84,
        4,
        transferCount,
        9,
        1,
        0
    };
}

FeedbackInTransferConfig captureConfig() {
    FeedbackInTransferConfig capture = config(1);
    capture.packetCapacityBytes = 56;
    capture.packetsPerTransfer = 4;
    capture.captureFrameBytes = 8;
    return capture;
}

void countsCaptureFramesWithoutExposingAudio() {
    FakeBackend backend;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    assert(transfers.allocate(captureConfig(), &consumer, &error));
    assert(transfers.submitAll(&error));
    assert(backend.allocated.front()->length == 4 * 56);
    for (int packet = 0; packet < 4; ++packet) {
        assert(backend.allocated.front()->iso_packet_desc[packet].length == 56U);
    }

    backend.completeCapture(0, {
        { LIBUSB_TRANSFER_COMPLETED, 48 },
        { LIBUSB_TRANSFER_ERROR, 0 },
        { LIBUSB_TRANSFER_COMPLETED, 56 },
        { LIBUSB_TRANSFER_COMPLETED, 0 }
    });
    const RecordedCompletion& partial = consumer.completions.back();
    assert(partial.status == FeedbackInCompletionStatus::Completed);
    assert(partial.payload.empty());
    assert(partial.capture.frames == 13U);
    assert(partial.capture.measuredPackets == 3U);
    assert(partial.capture.lostPackets == 1U);
    assert(transfers.snapshot().inFlight == 1U);
    assert(transfers.snapshot().packetErrors == 1U);

    // 不是整帧的长度说明声道数或位宽判断有误，不能拿来计数
    const FakeBackend::CapturePacket misaligned { LIBUSB_TRANSFER_COMPLETED, 50 };
    backend.completeCapture(0, { misaligned, misaligned, misaligned, misaligned });
    assert(consumer.completions.back().status == FeedbackInCompletionStatus::InvalidLength);
    assert(consumer.completions.back().capture.lostPackets == 4U);

    const FakeBackend::CapturePacket lost { LIBUSB_TRANSFER_ERROR, 0 };
    backend.completeCapture(0, { lost, lost, lost, lost });
    assert(consumer.completions.back().status == FeedbackInCompletionStatus::PacketError);
    assert(consumer.completions.back().capture.lostPackets == 4U);

    // 整个传输出错时没有逐包结果，但这批包的时间同样已经过去
    backend.complete(0, LIBUSB_TRANSFER_ERROR, LIBUSB_TRANSFER_ERROR, nullptr, 0, 0);
    assert(consumer.completions.back().status == FeedbackInCompletionStatus::TransferError);
    assert(consumer.completions.back().capture.measuredPackets == 0U);
    assert(consumer.completions.back().capture.lostPackets == 4U);

    consumer.allowResubmit = false;
    backend.completeCapture(0, { lost, { LIBUSB_TRANSFER_NO_DEVICE, 0 }, lost, lost });
    assert(consumer.completions.back().status == FeedbackInCompletionStatus::NoDevice);
    assert(transfers.beginStop(&error));
    assert(transfers.freeDrained(&error));
}

void rejectsInvalidCaptureConfiguration() {
    FakeBackend backend;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    auto invalid = captureConfig();
    invalid.captureFrameBytes = 0;
    assert(!transfers.allocate(invalid, &consumer, &error));
    invalid = captureConfig();
    invalid.packetsPerTransfer = 0;
    assert(!transfers.allocate(invalid, &consumer, &error));
    invalid = captureConfig();
    invalid.packetsPerTransfer = 129;
    assert(!transfers.allocate(invalid, &consumer, &error));
    invalid = captureConfig();
    invalid.captureFrameBytes = 57;
    assert(!transfers.allocate(invalid, &consumer, &error));
    assert(backend.allocateCalls == 0);
}

void submitsCompletesAndResubmitsIndependently() {
    FakeBackend backend;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    assert(transfers.allocate(config(), &consumer, &error));
    assert(error.empty());
    assert(transfers.submitAll(&error));
    auto state = transfers.snapshot();
    assert(state.state == FeedbackInTransferSetState::Running);
    assert(state.allocated == 2U);
    assert(state.inFlight == 2U);

    const std::array<uint8_t, 4> payload { 0x00, 0x00, 0x06, 0x00 };
    backend.complete(
        0,
        LIBUSB_TRANSFER_COMPLETED,
        LIBUSB_TRANSFER_COMPLETED,
        payload.data(),
        payload.size(),
        static_cast<unsigned int>(payload.size())
    );
    state = transfers.snapshot();
    assert(state.inFlight == 2U);
    assert(state.submissions == 3U);
    assert(state.completions == 1U);
    assert(consumer.completions.size() == 1U);
    assert(consumer.completions.front().generation == 9U);
    assert(consumer.completions.front().payload ==
        std::vector<uint8_t>(payload.begin(), payload.end()));

    assert(transfers.beginStop(&error));
    backend.complete(
        0,
        LIBUSB_TRANSFER_CANCELLED,
        LIBUSB_TRANSFER_CANCELLED,
        nullptr,
        0,
        0
    );
    backend.complete(
        1,
        LIBUSB_TRANSFER_CANCELLED,
        LIBUSB_TRANSFER_CANCELLED,
        nullptr,
        0,
        0
    );
    state = transfers.snapshot();
    assert(state.state == FeedbackInTransferSetState::Drained);
    assert(state.inFlight == 0U);
    assert(transfers.freeDrained(&error));
    assert(backend.freed.size() == 2U);
}

void rejectsInvalidLengthsWithoutResubmit() {
    FakeBackend backend;
    RecordingConsumer consumer;
    consumer.allowResubmit = false;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    assert(transfers.allocate(config(1), &consumer, &error));
    assert(transfers.submitAll(&error));
    backend.complete(
        0,
        LIBUSB_TRANSFER_COMPLETED,
        LIBUSB_TRANSFER_COMPLETED,
        nullptr,
        0,
        5
    );
    const auto state = transfers.snapshot();
    assert(state.invalidLengths == 1U);
    assert(state.inFlight == 0U);
    assert(consumer.completions.front().status ==
        FeedbackInCompletionStatus::InvalidLength);
    assert(transfers.beginStop(&error));
    assert(transfers.freeDrained(&error));
}

void cancelNotFoundWaitsForCallbackInDelivery() {
    FakeBackend backend;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    assert(transfers.allocate(config(1), &consumer, &error));
    assert(transfers.submitAll(&error));
    // 传输刚好完成：libusb 已摘掉在途标记，回调还没进来
    backend.beginDelivery(0);
    assert(transfers.beginStop(&error));
    auto state = transfers.snapshot();
    assert(state.cancelNotFound == 1U);
    assert(state.state == FeedbackInTransferSetState::Stopping);
    assert(state.inFlight == 1U);
    assert(!transfers.freeDrained(&error));
    assert(backend.freed.empty());

    const std::array<uint8_t, 4> payload { 0x00, 0x00, 0x06, 0x00 };
    backend.complete(
        0,
        LIBUSB_TRANSFER_COMPLETED,
        LIBUSB_TRANSFER_COMPLETED,
        payload.data(),
        payload.size(),
        static_cast<unsigned int>(payload.size())
    );
    state = transfers.snapshot();
    assert(state.state == FeedbackInTransferSetState::Drained);
    assert(state.transferErrors == 0U);
    assert(state.submissions == 1U);
    assert(consumer.completions.size() == 1U);
    assert(transfers.freeDrained(&error));
    assert(backend.freed.size() == 1U);
}

void repeatedStopCancelsEachTransferOnce() {
    FakeBackend backend;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    assert(transfers.allocate(config(), &consumer, &error));
    assert(transfers.submitAll(&error));
    for (int stop = 0; stop < 3; ++stop) {
        assert(transfers.beginStop(&error));
        assert(error.empty());
    }
    auto state = transfers.snapshot();
    assert(backend.cancelled.size() == 2U);
    assert(state.state == FeedbackInTransferSetState::Stopping);
    assert(state.inFlight == 2U);
    assert(state.cancelNotFound == 0U);
    assert(!transfers.freeDrained(&error));
    assert(backend.freed.empty());

    deliverCancelled(&backend, 0);
    deliverCancelled(&backend, 1);
    state = transfers.snapshot();
    assert(state.state == FeedbackInTransferSetState::Drained);
    assert(state.transferErrors == 0U);
    assert(transfers.beginStop(&error));
    assert(backend.cancelled.size() == 2U);
    assert(transfers.freeDrained(&error));
    assert(backend.freed.size() == 2U);
}

void secondStopKeepsTransferUntilLateCallback() {
    FakeBackend backend;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    assert(transfers.allocate(config(1), &consumer, &error));
    assert(transfers.submitAll(&error));
    assert(transfers.beginStop(&error));
    // 回调没到时再次停止：libusb 对已在取消中的传输只会返回 NOT_FOUND
    assert(transfers.beginStop(&error));
    auto state = transfers.snapshot();
    assert(state.state == FeedbackInTransferSetState::Stopping);
    assert(state.inFlight == 1U);
    assert(!transfers.freeDrained(&error));
    assert(error == "feedback_transfer_free_requires_drained");
    assert(backend.freed.empty());

    deliverCancelled(&backend, 0);
    state = transfers.snapshot();
    assert(state.state == FeedbackInTransferSetState::Drained);
    assert(state.completions == 1U);
    assert(state.transferErrors == 0U);
    assert(consumer.completions.size() == 1U);
    assert(consumer.completions.front().status == FeedbackInCompletionStatus::Cancelled);
    assert(transfers.freeDrained(&error));
    assert(!transfers.freeDrained(&error));
    assert(backend.freed.size() == 1U);
}

void deviceLossDuringStopWaitsForDisconnectCallbacks() {
    FakeBackend backend;
    backend.cancelResult = LIBUSB_ERROR_NO_DEVICE;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    assert(transfers.allocate(config(), &consumer, &error));
    assert(transfers.submitAll(&error));
    assert(!transfers.beginStop(&error));
    assert(error == "feedback_transfer_cancel_failed");
    auto state = transfers.snapshot();
    assert(state.cancelErrors == 2U);
    assert(state.state == FeedbackInTransferSetState::Stopping);
    assert(state.inFlight == 2U);
    assert(!transfers.freeDrained(&error));

    assert(transfers.beginStop(&error));
    assert(backend.cancelled.size() == 2U);
    assert(transfers.snapshot().inFlight == 2U);
    assert(!transfers.freeDrained(&error));
    assert(backend.freed.empty());

    // 设备断开后 libusb 以 NO_DEVICE 补齐每个回调
    for (size_t slot = 0; slot < 2; ++slot) {
        backend.complete(slot, LIBUSB_TRANSFER_NO_DEVICE, LIBUSB_TRANSFER_NO_DEVICE, nullptr, 0, 0);
    }
    state = transfers.snapshot();
    assert(state.state == FeedbackInTransferSetState::Drained);
    assert(consumer.completions.size() == 2U);
    assert(consumer.completions[0].status == FeedbackInCompletionStatus::NoDevice);
    assert(consumer.completions[1].status == FeedbackInCompletionStatus::NoDevice);
    assert(transfers.freeDrained(&error));
    assert(backend.freed.size() == 2U);
}

void pauseDrainTimeoutThenCloseFreesOnlyAfterCallbacks() {
    FakeBackend backend;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    assert(transfers.allocate(config(), &consumer, &error));
    assert(transfers.submitAll(&error));

    // 暂停：取消后只等到一个回调就超时，传输留在隔离区
    assert(transfers.beginStop(&error));
    deliverCancelled(&backend, 0);
    assert(transfers.snapshot().inFlight == 1U);
    assert(!transfers.freeDrained(&error));

    // 关闭：再次停止同一组传输，仍然要等剩下的回调
    assert(transfers.beginStop(&error));
    auto state = transfers.snapshot();
    assert(state.state == FeedbackInTransferSetState::Stopping);
    assert(state.inFlight == 1U);
    assert(state.cancelNotFound == 0U);
    assert(!transfers.freeDrained(&error));
    assert(backend.freed.empty());

    // 隔离区事件泵收到迟到的回调后才释放，每个传输只释放一次
    deliverCancelled(&backend, 1);
    state = transfers.snapshot();
    assert(state.state == FeedbackInTransferSetState::Drained);
    assert(state.transferErrors == 0U);
    assert(transfers.freeDrained(&error));
    assert(backend.freed.size() == 2U);
    assert(backend.freed[0] != backend.freed[1]);
}

void partialSubmitFailureRemainsDrainable() {
    FakeBackend backend;
    backend.failSubmitAt = 2;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    assert(transfers.allocate(config(), &consumer, &error));
    assert(!transfers.submitAll(&error));
    assert(error == "feedback_transfer_submit_failed");
    assert(transfers.snapshot().inFlight == 1U);
    assert(transfers.beginStop(&error));
    backend.complete(
        0,
        LIBUSB_TRANSFER_CANCELLED,
        LIBUSB_TRANSFER_CANCELLED,
        nullptr,
        0,
        0
    );
    assert(transfers.snapshot().state == FeedbackInTransferSetState::Drained);
    assert(transfers.freeDrained(&error));
}

void callbackResubmitFailureRemainsDrainable() {
    FakeBackend backend;
    backend.failSubmitAt = 2;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    assert(transfers.allocate(config(1), &consumer, &error));
    assert(transfers.submitAll(&error));

    const std::array<uint8_t, 4> payload { 0x00, 0x00, 0x06, 0x00 };
    backend.complete(
        0, LIBUSB_TRANSFER_COMPLETED, LIBUSB_TRANSFER_COMPLETED, payload.data(),
        payload.size(), static_cast<unsigned int>(payload.size())
    );
    const auto state = transfers.snapshot();
    assert(state.state == FeedbackInTransferSetState::Failed);
    assert(state.inFlight == 0U);
    assert(state.transferErrors == 1U);
    assert(transfers.beginStop(&error));
    assert(transfers.freeDrained(&error));
}

void rejectsInvalidConfigurationAndExposesNames() {
    FakeBackend backend;
    RecordingConsumer consumer;
    FeedbackInTransferSet transfers(&backend);
    std::string error;
    auto invalid = config();
    invalid.endpointAddress = 0x04;
    assert(!transfers.allocate(invalid, &consumer, &error));
    assert(error == "feedback_transfer_config_invalid");
    assert(std::string(neri::usb::feedback::feedbackInTransferSetStateName(
        FeedbackInTransferSetState::Stopping
    )) == "stopping");
    assert(std::string(neri::usb::feedback::feedbackInCompletionStatusName(
        FeedbackInCompletionStatus::PacketError
    )) == "packet_error");
}

} // namespace

int main() {
    submitsCompletesAndResubmitsIndependently();
    rejectsInvalidLengthsWithoutResubmit();
    cancelNotFoundWaitsForCallbackInDelivery();
    repeatedStopCancelsEachTransferOnce();
    secondStopKeepsTransferUntilLateCallback();
    deviceLossDuringStopWaitsForDisconnectCallbacks();
    pauseDrainTimeoutThenCloseFreesOnlyAfterCallbacks();
    partialSubmitFailureRemainsDrainable();
    callbackResubmitFailureRemainsDrainable();
    rejectsInvalidConfigurationAndExposesNames();
    countsCaptureFramesWithoutExposingAudio();
    rejectsInvalidCaptureConfiguration();
    return 0;
}
