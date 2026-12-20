package workflow

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"time"

	amqp "github.com/rabbitmq/amqp091-go"
)

const (
	runs  = "resume.runs"
	pages = "resume.pages"
	dead  = "resume.dead"
)

var delays = [...]string{"resume.retry.5s", "resume.retry.30s"}

type pageJob struct {
	VersionID string `json:"versionId"`
	PageNo    int    `json:"pageNo"`
	Attempt   int    `json:"attempt,omitempty"`
}

// A single process owns the consumers. Losing a channel stops the process so
// Compose can restart it with the same durable queues and unacked deliveries.
func (s *Service) Start(ctx context.Context, workers int, url string, stop context.CancelFunc) error {
	conn, err := amqp.Dial(url)
	if err != nil {
		return fmt.Errorf("RabbitMQ: %w", err)
	}
	s.conn = conn
	pub, err := conn.Channel()
	if err != nil {
		return err
	}
	if err = pub.Confirm(false); err != nil {
		return err
	}
	if err := declareQueues(pub); err != nil {
		return err
	}
	s.publish = publisher(pub)
	if err := s.recoverTasks(ctx); err != nil {
		return err
	}
	ch, err := conn.Channel()
	if err != nil {
		return err
	}
	if err = ch.Qos(workers, 0, false); err != nil {
		return err
	}
	// Cancel delivery immediately on shutdown, but let work in progress
	// finish before Compose's stop deadline.
	work, cancel := context.WithCancel(context.WithoutCancel(ctx))
	s.cancelWork = cancel
	context.AfterFunc(ctx, func() { time.AfterFunc(20*time.Second, cancel) })
	for name, handle := range map[string]func(context.Context, []byte) error{runs: s.handleRun, pages: s.handlePage} {
		deliveries, err := ch.ConsumeWithContext(ctx, name, "", false, false, false, false, nil)
		if err != nil {
			return err
		}
		for range workers {
			s.workers.Go(func() {
				consume(ctx, work, name, deliveries, handle)
				if ctx.Err() == nil {
					slog.Error("RabbitMQ 消费通道已关闭", "queue", name)
					stop()
				}
			})
		}
	}
	return nil
}

func declareQueues(pub *amqp.Channel) error {
	for name, args := range map[string]amqp.Table{
		dead:      nil,
		runs:      {"x-dead-letter-exchange": "", "x-dead-letter-routing-key": dead},
		pages:     {"x-dead-letter-exchange": "", "x-dead-letter-routing-key": dead},
		delays[0]: {"x-message-ttl": 5000, "x-dead-letter-exchange": "", "x-dead-letter-routing-key": pages},
		delays[1]: {"x-message-ttl": 30000, "x-dead-letter-exchange": "", "x-dead-letter-routing-key": pages},
	} {
		if _, err := pub.QueueDeclare(name, true, false, false, false, args); err != nil {
			return err
		}
	}
	return nil
}

func publisher(pub *amqp.Channel) func(context.Context, string, []byte) error {
	return func(ctx context.Context, route string, body []byte) error {
		confirm, err := pub.PublishWithDeferredConfirmWithContext(ctx, "", route, false, false, amqp.Publishing{DeliveryMode: amqp.Persistent, Body: body})
		if err != nil {
			return err
		}
		timed, cancel := context.WithTimeout(ctx, 5*time.Second)
		defer cancel()
		ok, err := confirm.WaitContext(timed)
		if err != nil {
			return err
		}
		if !ok {
			return errors.New("RabbitMQ 未确认投递")
		}
		return nil
	}
}

func consume(ctx, work context.Context, name string, deliveries <-chan amqp.Delivery, handle func(context.Context, []byte) error) {
	for d := range deliveries {
		if ctx.Err() != nil {
			return
		}
		err := handle(work, d.Body)
		if work.Err() != nil {
			return
		}
		if err != nil {
			slog.Error("任务处理失败", "queue", name, "error", err)
			err = d.Nack(false, false)
		} else {
			err = d.Ack(false)
		}
		if err != nil {
			slog.Error("确认任务失败", "error", err)
			return
		}
	}
}

func (s *Service) Wait() {
	s.workers.Wait()
	s.cancelWork()
	if err := s.conn.Close(); err != nil && !errors.Is(err, amqp.ErrClosed) {
		slog.Error("关闭消息连接失败", "error", err)
	}
}

func (s *Service) publishPage(ctx context.Context, job pageJob) error {
	route := pages
	if job.Attempt > 0 {
		route = delays[job.Attempt-1]
	}
	body, err := json.Marshal(job)
	if err != nil {
		return err
	}
	return s.publish(ctx, route, body)
}
